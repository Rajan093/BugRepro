package io.bugrepro.eval;

import com.github.javaparser.JavaParser;
import com.github.javaparser.ParseResult;
import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.body.TypeDeclaration;
import io.bugrepro.sandbox.RunContainer;

import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * Leak guard: Defects4J's buggy checkout already contains the developer's tests that expose the bug.
 * Remove those test methods (and .git, whose tags point at the fix) before the agent sees anything.
 */
public final class TriggerTestRemover {

    private static final JavaParser PARSER = new JavaParser(
            new ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.BLEEDING_EDGE));

    private TriggerTestRemover() {}

    /** triggers look like "org.apache.commons.csv.CSVParserTest::testGetLineNumberWithCR". */
    public static int remove(RunContainer c, String repoDir, String testDir, List<String> triggers) {
        Map<String, Set<String>> byClass = new HashMap<>();
        for (String t : triggers) {
            int sep = t.indexOf("::");
            if (sep < 0) continue;
            byClass.computeIfAbsent(t.substring(0, sep), k -> new TreeSet<>()).add(t.substring(sep + 2));
        }
        int removed = 0;
        for (Map.Entry<String, Set<String>> e : byClass.entrySet()) {
            String outer = e.getKey().contains("$") ? e.getKey().substring(0, e.getKey().indexOf('$')) : e.getKey();
            String file = testDir + "/" + outer.replace('.', '/') + ".java";
            String src = c.readFile(file);
            if (src == null) continue;
            ParseResult<CompilationUnit> pr = PARSER.parse(src);
            if (pr.getResult().isEmpty()) {
                c.exec("rm -f " + file, Duration.ofSeconds(20));
                removed += e.getValue().size();
                continue;
            }
            CompilationUnit cu = pr.getResult().get();
            for (TypeDeclaration<?> td : cu.findAll(TypeDeclaration.class)) {
                for (MethodDeclaration md : td.getMethods()) {
                    if (e.getValue().contains(md.getNameAsString())) {
                        md.remove();
                        removed++;
                    }
                }
            }
            c.writeFile(file, cu.toString());
        }
        c.exec("rm -rf " + repoDir + "/.git", Duration.ofSeconds(60));
        return removed;
    }
}
