package io.bugrepro.cli;

import io.bugrepro.core.AppContext;
import io.bugrepro.core.CodeGraphTools;
import io.bugrepro.core.Pipeline;
import io.bugrepro.core.RunResult;
import io.bugrepro.eval.BenchmarkRunner;
import io.bugrepro.eval.DatasetBuilder;
import io.bugrepro.eval.ResultsSummary;
import io.bugrepro.eval.RetrievalEval;
import io.bugrepro.llm.ProviderRegistry;
import io.bugrepro.util.Text;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Command line interface. Same core as the web app; benchmarks run only from here. */
public final class Cli {

    private static final Set<String> COMMANDS = Set.of("run", "index", "graph", "eval", "dataset", "models", "help");

    private Cli() {}

    public static boolean isCommand(String s) { return COMMANDS.contains(s); }

    public static int run(String[] args) {
        try {
            AppContext app = new AppContext();
            Map<String, String> o = options(args);
            switch (args[0]) {
                case "run" -> { return runOne(app, o); }
                case "index", "graph" -> { return CodeGraphTools.run(app, args[0], o); }
                case "models" -> {
                    for (ProviderRegistry.ModelInfo m : app.providers.listModels(Map.of())) System.out.println(m.id());
                    return 0;
                }
                case "eval" -> { return eval(app, args, o); }
                case "dataset" -> {
                    if (args.length < 2 || !args[1].equals("add")) return usage();
                    new DatasetBuilder(app).add(req(o, "repo"), Integer.parseInt(req(o, "issue")), req(o, "fix-commit"), System.out::println);
                    return 0;
                }
                default -> { return usage(); }
            }
        } catch (IllegalArgumentException e) {
            System.err.println("error: " + e.getMessage());
            return 2;
        } catch (Exception e) {
            System.err.println("error: " + e.getClass().getSimpleName() + ": " + e.getMessage());
            return 1;
        }
    }

    private static int runOne(AppContext app, Map<String, String> o) throws Exception {
        String issueText = o.containsKey("issue-file") ? Files.readString(Path.of(o.get("issue-file"))) : o.get("issue-text");
        String issueUrl = o.get("issue");
        Pipeline.RunRequest req = new Pipeline.RunRequest("cli-" + Text.shortId(), req(o, "repo"), issueUrl, issueText,
                o.get("model"), o.getOrDefault("mode", "agent"), Integer.parseInt(o.getOrDefault("attempts", "5")), Map.of());
        RunResult r = app.pipeline.run(req, e -> {
            Object type = e.get("type");
            if ("step".equals(type)) {
                String st = String.valueOf(e.get("status"));
                String mark = st.equals("done") ? "✓" : st.equals("failed") ? "✗" : "▸";
                System.out.println(mark + " " + e.get("name") + ": " + e.get("detail"));
            } else if ("attempt".equals(type)) {
                System.out.println(("REPRODUCED".equals(e.get("outcome")) ? "  ✓" : "  ✗") + " attempt " + e.get("n") + ": " + e.get("summary"));
            } else if ("log".equals(type)) {
                System.out.println("  · " + e.get("message"));
            }
        });
        app.store.save(r);
        System.out.println();
        System.out.println(("REPRODUCED".equals(r.verdict) ? "✅ " : "❌ ") + r.verdict + (r.reason == null ? "" : ": " + r.reason));
        if (r.missing != null) System.out.println("   missing: " + r.missing);
        if (r.testCode != null) {
            Path outDir = Path.of(o.getOrDefault("out", "out")).resolve(r.runId);
            Files.createDirectories(outDir);
            String name = r.testPath.substring(r.testPath.lastIndexOf('/') + 1);
            Files.writeString(outDir.resolve(name), r.testCode);
            Files.writeString(outDir.resolve("repro.patch"), r.patch);
            if (r.contextText != null) Files.writeString(outDir.resolve("context.md"), r.contextText);
            System.out.println("   test:  " + outDir.resolve(name));
            System.out.println("   patch: " + outDir.resolve("repro.patch") + "  (git apply repro.patch)");
            System.out.println("   put it at " + r.testPath + ", then run: " + r.runCommand);
        }
        return "REPRODUCED".equals(r.verdict) ? 0 : 3;
    }

    private static int eval(AppContext app, String[] args, Map<String, String> o) {
        if (args.length > 1 && args[1].equals("table")) {
            System.out.println(ResultsSummary.markdown(ResultsSummary.build(app.evalDir)));
            return 0;
        }
        boolean force = o.containsKey("force");
        String mode = o.getOrDefault("mode", "agent");
        String model = o.getOrDefault("model", app.providers.defaultLocalChatModelId());
        int attempts = Integer.parseInt(o.getOrDefault("attempts", "5"));
        BenchmarkRunner bench = new BenchmarkRunner(app);
        if (args.length > 1 && args[1].equals("retrieval")) {
            String pid = req(o, "project");
            new RetrievalEval(app).runDefects4j(pid, bugIds(bench, pid, o), force, System.out::println);
            return 0;
        }
        String set = o.getOrDefault("set", "defects4j");
        if (set.equals("github")) {
            bench.runGithub(mode, model, attempts, force, System.out::println);
            return 0;
        }
        String pid = req(o, "project");
        bench.runDefects4j(pid, bugIds(bench, pid, o), mode, model, attempts, force, System.out::println);
        return 0;
    }

    /** --bugs 1,3,5-8 or --limit N (first N active bugs). */
    private static List<String> bugIds(BenchmarkRunner bench, String pid, Map<String, String> o) {
        List<String> ids = new ArrayList<>();
        if (o.containsKey("bugs")) {
            for (String part : o.get("bugs").split(",")) {
                if (part.contains("-")) {
                    int a = Integer.parseInt(part.substring(0, part.indexOf('-')).trim());
                    int b = Integer.parseInt(part.substring(part.indexOf('-') + 1).trim());
                    for (int i = a; i <= b; i++) ids.add(Integer.toString(i));
                } else {
                    ids.add(part.trim());
                }
            }
            return ids;
        }
        ids = bench.defects4jBugIds(pid);
        int limit = Integer.parseInt(o.getOrDefault("limit", "0"));
        return limit > 0 ? ids.subList(0, Math.min(limit, ids.size())) : ids;
    }

    private static Map<String, String> options(String[] args) {
        Map<String, String> o = new HashMap<>();
        for (int i = 1; i < args.length; i++) {
            if (!args[i].startsWith("--")) continue;
            String k = args[i].substring(2);
            if (i + 1 < args.length && !args[i + 1].startsWith("--")) o.put(k, args[++i]);
            else o.put(k, "true");
        }
        return o;
    }

    private static String req(Map<String, String> o, String k) {
        String v = o.get(k);
        if (v == null || v.isBlank()) throw new IllegalArgumentException("missing --" + k);
        return v;
    }

    private static int usage() {
        System.out.println("""
                BugRepro: turn bug reports into verified failing tests

                  bugrepro run   --repo <github-url|examples/name> (--issue <issue-url> | --issue-file <file>)
                                 [--model provider::model] [--mode agent|single] [--attempts 5]
                  bugrepro index --repo <github-url|examples/name>
                  bugrepro graph --repo <github-url|examples/name> --who-calls Class.method
                  bugrepro models
                  bugrepro eval  --set defects4j --project Csv [--bugs 1,2,5-8 | --limit N] [--mode agent|single] [--model id] [--force]
                  bugrepro eval  --set github [--mode agent|single] [--model id]
                  bugrepro eval  retrieval --project Csv [--bugs ... | --limit N]
                  bugrepro eval  table
                  bugrepro dataset add --repo <github-url> --issue <number> --fix-commit <sha>
                """);
        return 2;
    }
}
