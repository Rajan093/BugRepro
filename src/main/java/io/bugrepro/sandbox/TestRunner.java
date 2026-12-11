package io.bugrepro.sandbox;

import io.bugrepro.util.ExecResult;
import io.bugrepro.util.Text;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import javax.xml.parsers.DocumentBuilderFactory;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Set;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Compiles one generated test class against the project's prebuilt classpath and runs it.
 * Only this class is compiled, so each attempt takes seconds instead of a full build.
 */
public final class TestRunner {

    private static final Pattern RUN_COUNT = Pattern.compile("Tests run: (\\d+),\\s+Failures: (\\d+)");

    public TestResult run(RunContainer c, ProjectInfo p, String pkg, String className, String source,
                          String workDir, Duration timeout) {
        String pkgPath = pkg == null || pkg.isBlank() ? "" : pkg.replace('.', '/') + "/";
        String file = workDir + "/src/" + pkgPath + className + ".java";
        String fqcn = pkg == null || pkg.isBlank() ? className : pkg + "." + className;
        c.exec("rm -rf " + workDir + " && mkdir -p " + workDir + "/out", Duration.ofSeconds(30));
        c.writeFile(file, source);

        long start = System.currentTimeMillis();
        String compile = """
                export JAVA_HOME=%s
                "$JAVA_HOME/bin/javac" -nowarn -encoding UTF-8 -proc:none -cp "$(cat %s)" -d %s/out %s 2>&1
                """.formatted(p.javaHome(), p.cpFile(), workDir, file);
        ExecResult cr = c.exec(compile, Duration.ofMinutes(3));
        if (!cr.ok()) {
            return new TestResult(TestResult.Status.COMPILE_ERROR, null, null, null,
                    cleanJavac(cr.combined(), workDir), System.currentTimeMillis() - start);
        }
        return p.junit().equals("5")
                ? runJupiter(c, p, fqcn, workDir, timeout, start)
                : runJUnit4(c, p, fqcn, workDir, timeout, start);
    }

    /**
     * JVM option that logs every class the test run loads to {@code workDir/classes.txt}, so the loop can check that a
     * failing test really went through the code the report is about. Needs Java 9+ unified logging; empty on JDK 8.
     */
    static String classLog(ProjectInfo p, String workDir) {
        return p.javaVersion() >= 9 ? "-Xlog:class+load=info:file=" + workDir + "/classes.txt:none" : "";
    }

    /**
     * Classes (dotted names, nested classes as Outer.Inner) loaded during the last run in {@code workDir}, without JDK and
     * test-framework classes; null when no class log exists (JDK 8).
     */
    public Set<String> loadedClasses(RunContainer c, String workDir) {
        ExecResult r = c.exec("f=" + workDir + "/classes.txt; [ -f $f ] || exit 3; cut -d' ' -f1 $f"
                + " | grep -v -E '^(java|javax|jdk|sun|com\\.sun|org\\.junit|junit|org\\.opentest4j|org\\.apiguardian|org\\.hamcrest)\\.' | sort -u",
                Duration.ofSeconds(30));
        if (r.exitCode() == 3) return null;
        Set<String> out = new java.util.HashSet<>();
        for (String line : r.stdout().split("\n")) if (!line.isBlank()) out.add(line.trim().replace('$', '.'));
        return out;
    }

    /** Runs an existing compiled test class (used to validate GitHub dataset entries). */
    public TestResult runExisting(RunContainer c, ProjectInfo p, String fqcn, String workDir, Duration timeout) {
        long start = System.currentTimeMillis();
        c.exec("mkdir -p " + workDir + "/out", Duration.ofSeconds(20));
        return p.junit().equals("5")
                ? runJupiter(c, p, fqcn, workDir, timeout, start)
                : runJUnit4(c, p, fqcn, workDir, timeout, start);
    }

    private TestResult runJUnit4(RunContainer c, ProjectInfo p, String fqcn, String workDir, Duration timeout, long start) {
        String runner = p.junit().equals("3") ? "junit.textui.TestRunner" : "org.junit.runner.JUnitCore";
        String script = """
                export JAVA_HOME=%s TZ=America/Los_Angeles
                cd %s
                "$JAVA_HOME/bin/java" -Xmx512m %s -cp "%s/out:$(cat %s)" %s %s 2>&1
                """.formatted(p.javaHome(), p.repoDir(), classLog(p, workDir), workDir, p.cpFile(), runner, fqcn);
        ExecResult r = c.exec(script, timeout);
        long ms = System.currentTimeMillis() - start;
        String out = r.combined();
        if (r.timedOut() || r.exitCode() == 124 || r.exitCode() == 137) {
            return new TestResult(TestResult.Status.TIMEOUT, null, null, null, Text.truncate(out, 2000), ms);
        }
        if (out.contains("No runnable methods") || out.contains("initializationError")
                || out.contains("No tests found") || out.contains("Could not find class")) {
            return new TestResult(TestResult.Status.NO_TESTS, null, null, null, Text.truncate(out, 2000), ms);
        }
        if (out.contains("\nOK (") || out.startsWith("OK (")) {
            return new TestResult(TestResult.Status.PASSED, null, null, null, Text.truncate(out, 2000), ms);
        }
        Matcher m = RUN_COUNT.matcher(out);
        if (m.find() && Integer.parseInt(m.group(1)) == 0) {
            return new TestResult(TestResult.Status.NO_TESTS, null, null, null, Text.truncate(out, 2000), ms);
        }
        return parseJUnit4Failure(out, ms);
    }

    /** Reads the first failure from JUnitCore text output. */
    static TestResult parseJUnit4Failure(String out, long ms) {
        List<String> lines = out.lines().toList();
        int i = 0;
        while (i < lines.size() && !lines.get(i).matches("^1\\) .*")) i++;
        if (i >= lines.size()) {
            // JUnit 3 text runner prints "There was 1 failure:" then "1) name(Class)..." on the same line
            return new TestResult(TestResult.Status.FAILED, "Unknown", Text.truncate(out, 300), "", Text.truncate(out, 3000), ms);
        }
        StringBuilder head = new StringBuilder();
        List<String> trace = new ArrayList<>();
        for (int j = i + 1; j < lines.size(); j++) {
            String l = lines.get(j);
            if (l.startsWith("\tat ") || l.startsWith("    at ")) {
                if (trace.size() < 40) trace.add(l.trim());
            } else if (!trace.isEmpty() || l.startsWith("FAILURES!!!") || l.matches("^2\\) .*")) {
                if (!trace.isEmpty() && l.startsWith("Caused by")) { trace.add(l.trim()); continue; }
                break;
            } else {
                head.append(head.isEmpty() ? "" : "\n").append(l);
            }
        }
        String h = head.toString().trim();
        String type = h;
        String msg = "";
        int colon = h.indexOf(':');
        if (colon > 0 && !h.substring(0, colon).contains(" ")) {
            type = h.substring(0, colon).trim();
            msg = h.substring(colon + 1).trim();
        } else if (h.contains(" ")) {
            type = h.substring(0, h.indexOf(' '));
            msg = h.substring(h.indexOf(' ') + 1);
        }
        return new TestResult(TestResult.Status.FAILED, type, msg, String.join("\n", trace), Text.truncate(out, 3000), ms);
    }

    private TestResult runJupiter(RunContainer c, ProjectInfo p, String fqcn, String workDir, Duration timeout, long start) {
        String script = """
                export JAVA_HOME=%1$s TZ=America/Los_Angeles
                cd %2$s
                rm -rf %3$s/reports
                "$JAVA_HOME/bin/java" -Xmx512m %6$s -jar /opt/junit-console.jar execute --disable-banner --details=none \\
                    --class-path "%3$s/out:$(cat %4$s)" --select-class %5$s --reports-dir %3$s/reports 2>&1
                echo "__EXIT=$?"
                cat %3$s/reports/*.xml 2>/dev/null | sed 's/^/__XML /'
                """.formatted(p.javaHome(), p.repoDir(), workDir, p.cpFile(), fqcn, classLog(p, workDir));
        ExecResult r = c.exec(script, timeout);
        long ms = System.currentTimeMillis() - start;
        if (r.timedOut() || r.exitCode() == 124 || r.exitCode() == 137) {
            return new TestResult(TestResult.Status.TIMEOUT, null, null, null, Text.truncate(r.combined(), 2000), ms);
        }
        StringBuilder xml = new StringBuilder();
        StringBuilder text = new StringBuilder();
        for (String l : r.stdout().lines().toList()) {
            if (l.startsWith("__XML ")) xml.append(l.substring(6)).append('\n');
            else text.append(l).append('\n');
        }
        return parseJupiterReport(xml.toString(), text.toString(), ms);
    }

    /** Parses the legacy XML report the JUnit console writes (one file per engine, concatenated). */
    static TestResult parseJupiterReport(String xmlConcat, String output, long ms) {
        int tests = 0;
        for (String part : xmlConcat.split("(?=<\\?xml)")) {
            if (part.isBlank()) continue;
            try {
                Document d = DocumentBuilderFactory.newInstance().newDocumentBuilder()
                        .parse(new ByteArrayInputStream(part.getBytes(StandardCharsets.UTF_8)));
                NodeList cases = d.getElementsByTagName("testcase");
                tests += cases.getLength();
                for (int i = 0; i < cases.getLength(); i++) {
                    Element tc = (Element) cases.item(i);
                    for (String tag : List.of("failure", "error")) {
                        NodeList f = tc.getElementsByTagName(tag);
                        if (f.getLength() > 0) {
                            Element fe = (Element) f.item(0);
                            String trace = fe.getTextContent();
                            List<String> at = trace.lines().filter(l -> l.trim().startsWith("at ")
                                    || l.trim().startsWith("Caused by")).limit(40).map(String::trim).toList();
                            String type = fe.getAttribute("type");
                            if (type.isBlank()) {
                                String first = trace.lines().findFirst().orElse("");
                                type = first.contains(":") ? first.substring(0, first.indexOf(':')) : first;
                            }
                            return new TestResult(TestResult.Status.FAILED, type, fe.getAttribute("message"),
                                    String.join("\n", at), Text.truncate(output, 3000), ms);
                        }
                    }
                }
            } catch (Exception ignored) {
                // malformed report part
            }
        }
        if (tests == 0) return new TestResult(TestResult.Status.NO_TESTS, null, null, null, Text.truncate(output, 2000), ms);
        return new TestResult(TestResult.Status.PASSED, null, null, null, Text.truncate(output, 2000), ms);
    }

    private static String cleanJavac(String out, String workDir) {
        return Text.truncate(out.replace(workDir + "/src/", ""), 4000);
    }
}
