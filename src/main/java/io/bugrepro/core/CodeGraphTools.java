package io.bugrepro.core;

import io.bugrepro.github.GitHubClient;
import io.bugrepro.index.CodeIndex;
import io.bugrepro.index.MethodNode;
import io.bugrepro.sandbox.ProjectInfo;
import io.bugrepro.sandbox.ProjectPreparer;
import io.bugrepro.sandbox.RunContainer;
import io.bugrepro.util.Text;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** `bugrepro index` and `bugrepro graph`: build the code graph for any Java repo and query or export it. No build needed. */
public final class CodeGraphTools {

    private CodeGraphTools() {}

    public static int run(AppContext app, String cmd, Map<String, String> o) throws Exception {
        String repo = o.get("repo");
        if (repo == null) throw new IllegalArgumentException("missing --repo");
        try (RunContainer c = RunContainer.start("graph-" + Text.shortId())) {
            String dir = "/work/repo";
            if (repo.startsWith("examples/")) {
                c.copyIn(app.examplesDir.resolve(repo.substring(9)), dir);
            } else {
                new ProjectPreparer().clone(c, GitHubClient.parseRepo(repo).cloneUrl(), null, dir, s -> { });
            }
            List<String> src = lines(c.exec("cd " + dir + " && find \"$PWD\" -type d -path '*/src/main/java' -not -path '*/build/*' -not -path '*/target/*'", Duration.ofMinutes(1)).stdout());
            List<String> tests = lines(c.exec("cd " + dir + " && find \"$PWD\" -type d -path '*/src/test/java' -not -path '*/build/*' -not -path '*/target/*'", Duration.ofMinutes(1)).stdout());
            ProjectInfo p = new ProjectInfo("none", dir, 17, "", src, tests, "4", "graph-" + Text.shortId());
            ReproSession.Indexed ix = app.session.index(c, p, EventSink.NONE);
            try {
                CodeIndex idx = ix.index();
                System.out.println(idx.productionClassCount() + " production classes, " + idx.methods.size() + " methods, "
                        + idx.edgeCount() + " call edges, " + idx.testMethods().size() + " test methods");
                if (cmd.equals("graph") && o.containsKey("who-calls")) whoCalls(idx, o.get("who-calls"));
                if (o.containsKey("export")) {
                    Path out = Path.of(o.get("export"));
                    Files.writeString(out, graphml(idx));
                    System.out.println("graph written to " + out + " (GraphML: open with Gephi or yEd)");
                }
            } finally {
                ix.cleanup();
            }
        }
        return 0;
    }

    private static void whoCalls(CodeIndex idx, String target) {
        String cls = target.contains(".") ? target.substring(0, target.lastIndexOf('.')) : null;
        String name = target.substring(target.lastIndexOf('.') + 1);
        List<MethodNode> hits = idx.methods.values().stream()
                .filter(m -> m.name.equals(name) && (cls == null || m.className.equals(cls) || m.classFqcn.endsWith(cls))).toList();
        if (hits.isEmpty()) System.out.println("no method named " + target);
        for (MethodNode m : hits) {
            System.out.println("\n" + m.displayName() + "  [" + m.visibility.name().toLowerCase() + "]");
            printCallers(idx, m.id, 1, new HashSet<>());
        }
    }

    private static void printCallers(CodeIndex idx, String id, int depth, Set<String> seen) {
        if (depth > 4 || !seen.add(id)) return;
        for (String c : idx.callersOf(id)) {
            MethodNode m = idx.methods.get(c);
            String tag = m.isTest ? " (test)" : idx.callableFromTest(m) ? " (callable from a test)" : "";
            System.out.println("  ".repeat(depth) + "<- " + m.displayName() + tag);
            if (!m.isTest) printCallers(idx, c, depth + 1, seen);
        }
    }

    static String graphml(CodeIndex idx) {
        StringBuilder sb = new StringBuilder("""
                <?xml version="1.0" encoding="UTF-8"?>
                <graphml xmlns="http://graphml.graphdrawing.org/xmlns">
                <key id="label" for="node" attr.name="label" attr.type="string"/>
                <key id="kind" for="node" attr.name="kind" attr.type="string"/>
                <graph edgedefault="directed">
                """);
        List<String> ids = new ArrayList<>(idx.methods.keySet());
        for (int i = 0; i < ids.size(); i++) {
            MethodNode m = idx.methods.get(ids.get(i));
            sb.append("<node id=\"n").append(i).append("\"><data key=\"label\">").append(esc(m.displayName()))
                    .append("</data><data key=\"kind\">").append(m.isTest ? "test" : m.inTestFile ? "test-helper" : "code")
                    .append("</data></node>\n");
        }
        Map<String, Integer> pos = new java.util.HashMap<>();
        for (int i = 0; i < ids.size(); i++) pos.put(ids.get(i), i);
        int e = 0;
        for (String from : ids) {
            for (String to : idx.calleesOf(from)) {
                Integer t = pos.get(to);
                if (t != null) sb.append("<edge id=\"e").append(e++).append("\" source=\"n").append(pos.get(from))
                        .append("\" target=\"n").append(t).append("\"/>\n");
            }
        }
        return sb.append("</graph>\n</graphml>\n").toString();
    }

    private static String esc(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }

    private static List<String> lines(String s) {
        List<String> out = new ArrayList<>();
        for (String l : s.split("\n")) if (!l.isBlank()) out.add(l.trim());
        return out;
    }
}
