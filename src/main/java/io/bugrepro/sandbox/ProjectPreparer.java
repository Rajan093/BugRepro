package io.bugrepro.sandbox;

import io.bugrepro.util.ExecResult;
import io.bugrepro.util.Text;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Clones and builds a repo inside the sandbox, and exports what's needed to compile and run one test. */
public final class ProjectPreparer {

    private static final Duration BUILD_TIMEOUT = Duration.ofMinutes(25);

    private static final String MVN_SKIPS = String.join(" ",
            "-DskipTests", "-Dmaven.javadoc.skip=true", "-Drat.skip=true", "-Dcheckstyle.skip=true",
            "-Dspotbugs.skip=true", "-Djacoco.skip=true", "-Denforcer.skip=true", "-Danimal.sniffer.skip=true",
            "-Dlicense.skip=true", "-Dspotless.check.skip=true", "-Dspotless.apply.skip=true", "-Dpmd.skip=true",
            "-Dcpd.skip=true", "-Dmaven.source.skip=true", "-Dgpg.skip=true", "-Djapicmp.skip=true",
            "-Drevapi.skip=true", "-Dbnd.skip=true", "-Dmoditect.skip=true");

    /** git clone (shallow unless a commit is given) into dir. */
    public void clone(RunContainer c, String cloneUrl, String commit, String dir, Consumer<String> log) {
        String script = commit == null
                ? "set -e\nrm -rf " + dir + "\ngit clone -q --depth 1 " + Text.shq(cloneUrl) + " " + dir
                        + "\ncd " + dir + " && git rev-parse HEAD\n"
                : "set -e\nrm -rf " + dir + "\ngit clone -q " + Text.shq(cloneUrl) + " " + dir
                        + "\ncd " + dir + " && git checkout -q " + Text.shq(commit) + " && git rev-parse HEAD\n";
        log.accept("cloning " + cloneUrl);
        ExecResult r = c.exec(script, Duration.ofMinutes(10));
        if (!r.ok()) throw new SandboxException("git clone failed: " + Text.truncate(r.combined(), 800));
    }

    /** Detects Maven or Gradle and builds; the repo must already be at dir. */
    public ProjectInfo prepare(RunContainer c, String dir, Consumer<String> log) {
        ExecResult files = c.exec("cd " + dir + " && ls -1", Duration.ofSeconds(30));
        List<String> top = Arrays.asList(files.stdout().split("\n"));
        String rev = c.exec("cd " + dir + " && (git rev-parse HEAD 2>/dev/null || find . -name '*.java' -type f -exec md5sum {} + | sort | md5sum | cut -c1-16)",
                Duration.ofSeconds(30)).stdout().trim();
        if (top.contains("pom.xml")) return prepareMaven(c, dir, rev, log);
        if (top.contains("build.gradle") || top.contains("build.gradle.kts")
                || top.contains("settings.gradle") || top.contains("settings.gradle.kts")) {
            return prepareGradle(c, dir, rev, log);
        }
        throw new SandboxException("no pom.xml or build.gradle at the repo root: only Maven and Gradle are supported");
    }

    private ProjectInfo prepareMaven(RunContainer c, String dir, String rev, Consumer<String> log) {
        String pom = c.readFile(dir + "/pom.xml");
        int declared = pickJdk(detectMavenJava(pom == null ? "" : pom));
        String cpFile = dir + "/.bugrepro-cp.txt";
        java.util.function.IntFunction<String> scriptFor = jv -> """
                set -e
                cd %s
                export JAVA_HOME=/opt/jdk/%d PATH=/opt/jdk/%d/bin:$PATH
                # --fail-at-end: in a multi-module build, a broken side module (packaging checks, samples)
                # must not stop the modules that did build from being used.
                if ! mvn -B -q -fae %s test-compile dependency:build-classpath \\
                    -Dmdep.outputFile=bugrepro-cp.txt -Dmdep.includeScope=test > /work/build.log 2>&1; then
                  if [ -z "$(find . -name bugrepro-cp.txt -print -quit)" ]; then tail -60 /work/build.log; exit 1; fi
                  grep -o 'on project [^:]*' /work/build.log | sort -u | sed 's/^on project /BUGREPRO_SKIPPED /'
                fi
                CP=""
                for d in $(find "$PWD" -type d \\( -path '*/target/classes' -o -path '*/target/test-classes' \\)); do CP="$CP:$d"; done
                for f in $(find "$PWD" -name bugrepro-cp.txt); do CP="$CP:$(cat "$f")"; done
                echo "$CP" > %s
                """.formatted(dir, jv, jv, MVN_SKIPS, cpFile);
        int used = buildWithFallback(c, "Maven", declared, scriptFor, log);
        return finish(c, dir, "maven", used, cpFile, rev);
    }

    private ProjectInfo prepareGradle(RunContainer c, String dir, String rev, Consumer<String> log) {
        String build = c.exec("cd " + dir + " && cat build.gradle build.gradle.kts */build.gradle */build.gradle.kts"
                + " gradle.properties 2>/dev/null | head -c 200000", Duration.ofSeconds(30)).stdout();
        int declared = pickJdk(detectGradleJava(build));
        String cpFile = dir + "/.bugrepro-cp.txt";
        java.util.function.IntFunction<String> scriptFor = jv -> """
                set -e
                cd %s
                export JAVA_HOME=/opt/jdk/%d PATH=/opt/jdk/%d/bin:$PATH
                GW=gradle
                if [ -f ./gradlew ]; then chmod +x ./gradlew; GW=./gradlew; fi
                cat > /work/bugrepro-cp.gradle <<'GRADLE'
                allprojects {
                  tasks.register('bugreproClasspath') {
                    doLast {
                      def ss = project.extensions.findByName('sourceSets')
                      if (ss != null && ss.findByName('test') != null) {
                        println('BUGREPRO_CP=' + ss.getByName('test').runtimeClasspath.asPath)
                      }
                    }
                  }
                }
                GRADLE
                $GW -q --no-daemon -I /work/bugrepro-cp.gradle testClasses bugreproClasspath > /work/build.log 2>&1 \\
                  || { tail -60 /work/build.log; exit 1; }
                grep '^BUGREPRO_CP=' /work/build.log | sed 's/^BUGREPRO_CP=//' | tr '\\n' ':' > %s
                """.formatted(dir, jv, jv, cpFile);
        int used = buildWithFallback(c, "Gradle", declared, scriptFor, log);
        return finish(c, dir, "gradle", used, cpFile, rev);
    }

    private ProjectInfo finish(RunContainer c, String dir, String tool, int jv, String cpFile, String rev) {
        List<String> src = lines(c.exec("cd " + dir + " && find \"$PWD\" -type d -path '*/src/main/java'"
                + " -not -path '*/build/*' -not -path '*/target/*'", Duration.ofSeconds(60)).stdout());
        List<String> tests = lines(c.exec("cd " + dir + " && find \"$PWD\" -type d -path '*/src/test/java'"
                + " -not -path '*/build/*' -not -path '*/target/*'", Duration.ofSeconds(60)).stdout());
        if (src.isEmpty()) throw new SandboxException("no src/main/java directory found");
        String cp = c.readFile(cpFile);
        return new ProjectInfo(tool, dir, jv, cpFile, src, tests, junitFlavor(cp == null ? "" : cp), rev);
    }

    /** Defects4J checkout + compile. Version is like "3b" (buggy) or "3f" (fixed). */
    public ProjectInfo prepareDefects4j(RunContainer c, String pid, String version, String dir) {
        String tag = version;
        String script = """
                set -e
                export JAVA_HOME=/opt/jdk/11 PATH=/opt/jdk/11/bin:$PATH
                rm -rf %1$s
                defects4j checkout -p %2$s -v %3$s -w %1$s > /work/d4j-%3$s.log 2>&1 || { tail -30 /work/d4j-%3$s.log; exit 1; }
                cd %1$s
                defects4j compile >> /work/d4j-%3$s.log 2>&1 || { tail -30 /work/d4j-%3$s.log; exit 1; }
                defects4j export -p cp.test -o /work/cp-%3$s.txt > /dev/null
                # Old projects ship only JUnit 3: put Defects4J's JUnit 4 jar first so tests run under JUnitCore.
                if ! grep -q 'junit-4' /work/cp-%3$s.txt; then
                  printf '%%s' "/opt/defects4j/framework/projects/lib/junit-4.12-hamcrest-1.3.jar:$(cat /work/cp-%3$s.txt)" > /work/cp-%3$s.txt.tmp \
                    && mv /work/cp-%3$s.txt.tmp /work/cp-%3$s.txt
                fi
                defects4j export -p dir.src.classes -o /work/srcdir-%3$s.txt > /dev/null
                defects4j export -p dir.src.tests -o /work/testdir-%3$s.txt > /dev/null
                defects4j export -p tests.trigger -o /work/trigger-%3$s.txt > /dev/null
                defects4j export -p classes.modified -o /work/modified-%3$s.txt > /dev/null
                """.formatted(dir, pid, tag);
        ExecResult r = c.exec(script, BUILD_TIMEOUT);
        if (!r.ok()) throw new SandboxException("Defects4J checkout/compile failed:\n" + Text.truncate(r.combined(), 2000));
        String srcDir = dir + "/" + c.readFile("/work/srcdir-" + tag + ".txt").trim();
        String testDir = dir + "/" + c.readFile("/work/testdir-" + tag + ".txt").trim();
        String cpFile = "/work/cp-" + tag + ".txt";
        String cp = c.readFile(cpFile);
        // JUnit 4 is always on the Defects4J classpath now (see above); JUnit 4 also runs JUnit 3 style tests.
        String junit = junitFlavor(cp == null ? "" : cp).equals("5") ? "5" : "4";
        return new ProjectInfo("defects4j", dir, 11, cpFile, List.of(srcDir), List.of(testDir), junit, pid + "-" + tag);
    }

    public List<String> defects4jList(RunContainer c, String tag, String what) {
        String s = c.readFile("/work/" + what + "-" + tag + ".txt");
        return s == null ? List.of() : lines(s.replace(';', '\n'));
    }

    /** JDKs in the sandbox image, oldest first. */
    static final int[] JDKS = {8, 11, 17, 21};

    /** Build errors that mean "this JDK is too old for the build", as opposed to a broken project. */
    private static final Pattern JDK_TOO_OLD = Pattern.compile(
            "Unrecognized option: --add-|Could not create the Java Virtual Machine|invalid (?:target|source) release"
            + "|release version \\d+ not supported|invalid flag: --release|UnsupportedClassVersionError"
            + "|has been compiled by a more recent version|Unsupported class file major version"
            + "|class file has wrong version|requires (?:at least )?(?:Java|JDK) \\d+|Detected JDK [Vv]ersion");

    static boolean jdkTooOld(String buildOutput) {
        return buildOutput != null && JDK_TOO_OLD.matcher(buildOutput).find();
    }

    /**
     * Builds with the JDK the project declares. A project's declared version is the version its code targets, which can be
     * lower than what its build needs (e.g. Gson targets Java 8 but its build passes Java 9+ JVM options), so when the
     * failure looks like "JDK too old", it retries with each newer JDK. Returns the JDK that worked.
     */
    private static int buildWithFallback(RunContainer c, String tool, int declared,
                                         java.util.function.IntFunction<String> scriptFor, Consumer<String> log) {
        ExecResult last = null;
        for (int jv : JDKS) {
            if (jv < declared) continue;
            log.accept(tool + " project, building with JDK " + jv);
            last = c.exec(scriptFor.apply(jv), BUILD_TIMEOUT);
            if (last.ok()) {
                for (String line : last.stdout().split("\n")) {
                    if (line.startsWith("BUGREPRO_SKIPPED ")) {
                        log.accept("module " + line.substring(17).trim() + " didn't build and was skipped; the other modules are used");
                    }
                }
                return jv;
            }
            if (!jdkTooOld(last.combined())) break;
            log.accept("the build needs a newer JDK than " + jv + "; retrying");
        }
        throw new SandboxException(tool + " build failed:\n" + Text.truncate(last == null ? "" : last.combined(), 3000));
    }

    static int detectMavenJava(String pom) {
        for (String p : List.of("<maven\\.compiler\\.release>\\s*(?:1\\.)?(\\d+)",
                "<release>\\s*(?:1\\.)?(\\d+)\\s*</release>",
                "<maven\\.compiler\\.source>\\s*(?:1\\.)?(\\d+)",
                "<java\\.version>\\s*(?:1\\.)?(\\d+)",
                "<source>\\s*(?:1\\.)?(\\d+)\\s*</source>",
                "<maven\\.compiler\\.target>\\s*(?:1\\.)?(\\d+)")) {
            Matcher m = Pattern.compile(p).matcher(pom);
            if (m.find()) return Integer.parseInt(m.group(1));
        }
        return 17;
    }

    static int detectGradleJava(String build) {
        for (String p : List.of("languageVersion(?:\\.set)?\\s*[=(]?\\s*JavaLanguageVersion\\.of\\(\\s*(\\d+)",
                "JavaVersion\\.VERSION_(?:1_)?(\\d+)",
                "sourceCompatibility\\s*=\\s*['\"]?(?:1\\.)?(\\d+)",
                "jvmToolchain\\(\\s*(\\d+)")) {
            Matcher m = Pattern.compile(p).matcher(build);
            if (m.find()) return Integer.parseInt(m.group(1));
        }
        return 17;
    }

    /** Maps a requested Java version to a JDK the sandbox has (8, 11, 17, 21). */
    static int pickJdk(int v) {
        if (v <= 8) return 8;
        if (v <= 11) return 11;
        if (v <= 17) return 17;
        return 21;
    }

    static String junitFlavor(String cp) {
        String s = cp.toLowerCase();
        if (s.contains("junit-jupiter")) return "5";
        if (s.contains("junit-4") || s.contains("/junit/junit/4") || s.contains("junit4")) return "4";
        if (s.contains("junit-3") || s.contains("/junit/junit/3")) return "3";
        return "4";
    }

    private static List<String> lines(String s) {
        List<String> out = new ArrayList<>();
        for (String l : s.split("\n")) if (!l.isBlank()) out.add(l.trim());
        return out;
    }
}
