package io.bugrepro.core;

import io.bugrepro.github.Issue;
import io.bugrepro.index.Bm25Index;
import io.bugrepro.index.CodeIndex;
import io.bugrepro.index.EmbeddingIndex;
import io.bugrepro.llm.ChatModel;
import io.bugrepro.llm.EmbeddingModel;
import io.bugrepro.retrieval.ClueExtractor;
import io.bugrepro.retrieval.Clues;
import io.bugrepro.retrieval.ContextPack;
import io.bugrepro.retrieval.RetrievalResult;
import io.bugrepro.retrieval.Retriever;
import io.bugrepro.sandbox.ProjectInfo;
import io.bugrepro.sandbox.RunContainer;
import io.bugrepro.util.Text;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * Index -> read issue -> retrieve -> agent loop, for a project already prepared in a sandbox container
 * (whose network is already cut). Shared by normal runs and benchmark runs.
 */
public final class ReproSession {

    /** Everything built for one project version, reusable across retrieval modes. */
    public record Indexed(CodeIndex index, Bm25Index bm25, EmbeddingIndex embeddings, Path tempDir) {
        public void cleanup() { deleteQuietly(tempDir); }
    }

    private final AppContext app;

    ReproSession(AppContext app) {
        this.app = app;
    }

    /** Copies the source folders out of the sandbox and builds the symbol table, code graph, BM25 and embeddings. */
    public Indexed index(RunContainer c, ProjectInfo p, EventSink sink) {
        Path tmp;
        try {
            tmp = Files.createTempDirectory("bugrepro-src");
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        List<CodeIndex.SourceRoot> roots = new ArrayList<>();
        int i = 0;
        for (String dir : p.srcDirs()) roots.add(copy(c, p, dir, tmp.resolve("s" + i++), false));
        for (String dir : p.testDirs()) roots.add(copy(c, p, dir, tmp.resolve("t" + i++), true));
        CodeIndex index = CodeIndex.build(roots);
        Bm25Index bm25 = new Bm25Index(index);
        EmbeddingIndex emb = null;
        EmbeddingModel embedder = app.providers.embedder();
        if (embedder != null) {
            try {
                emb = EmbeddingIndex.build(index, embedder, app.dataDir.resolve("index-cache"), p.revision() + "|" + p.repoDir());
            } catch (Exception e) {
                sink.log("embeddings skipped: " + e.getMessage());
            }
        }
        return new Indexed(index, bm25, emb, tmp);
    }

    private static CodeIndex.SourceRoot copy(RunContainer c, ProjectInfo p, String dir, Path local, boolean test) {
        c.copyOut(dir, local);
        String rel = dir.startsWith(p.repoDir()) ? dir.substring(p.repoDir().length()) : dir;
        rel = rel.replaceAll("^/+", "");
        return new CodeIndex.SourceRoot(local, rel, test);
    }

    public RunResult reproduce(RunContainer c, ProjectInfo p, Issue issue, ChatModel model, AgentLoop.Mode mode,
                               int maxAttempts, RunResult result, EventSink sink) {
        long start = System.currentTimeMillis();
        result.buildTool = p.buildTool();
        result.revision = p.revision();

        sink.step("index", "running", "building the code graph");
        Indexed ix = index(c, p, sink);
        try {
            CodeIndex index = ix.index();
            result.indexClasses = (int) index.productionClassCount();
            result.indexMethods = index.methods.size();
            result.indexEdges = index.edgeCount();
            sink.step("index", "done", result.indexClasses + " classes, " + result.indexMethods + " methods, "
                    + result.indexEdges + " call edges" + (ix.embeddings() == null ? " (no embeddings)" : ""));

            sink.step("issue", "running", "reading the issue");
            Clues clues = ClueExtractor.extract(issue.title(), issue.body());
            Retriever retriever = new Retriever(index, ix.bm25(), ix.embeddings(), app.providers.helperModel());
            RetrievalResult r = retriever.retrieve(clues, Retriever.Mode.HYBRID_GRAPH);
            result.reportType = r.reportType().name();
            result.repoMapUsed = r.repoMapUsed();
            sink.step("issue", "done", describe(clues, r));

            sink.step("retrieve", "running", "finding the relevant code");
            int budget = Math.min(Math.max(model.contextTokens() / 2, 4000), 16000);
            ContextPack pack = ContextPack.build(clues, r, index, p, budget);
            result.seeds = r.seeds().stream().map(id -> index.methods.get(id).displayName()).toList();
            result.rankedClasses = r.rankedClasses().stream().limit(10).toList();
            result.entryPaths = r.entryPaths().stream().map(ep -> String.join(" -> ",
                    ep.chain().stream().map(id -> index.methods.get(id).displayName()).toList())).toList();
            result.exampleTests = r.exampleTests().stream().map(id -> index.methods.get(id).displayName()).toList();
            for (Map.Entry<String, List<String>> e : r.signals().entrySet()) {
                result.signalsSummary.add(e.getKey() + ": " + String.join(", ",
                        e.getValue().stream().limit(3).map(id -> index.methods.get(id).displayName()).toList()));
            }
            result.contextTokens = pack.tokens();
            result.contextText = pack.render();
            sink.step("retrieve", "done", (result.entryPaths.isEmpty() ? "suspects: " + String.join(", ", result.seeds.stream().limit(3).toList())
                    : "path: " + result.entryPaths.get(0)) + " · context " + result.contextTokens + " tokens");

            sink.step("loop", "running", mode == AgentLoop.Mode.SINGLE ? "one attempt (single prompt)" : "up to " + maxAttempts + " attempts");
            AgentLoop.LoopResult lr = new AgentLoop().run(pack, clues, index, model, c, p, mode, maxAttempts, sink);
            result.attempts = lr.attempts();
            for (AttemptRecord a : lr.attempts()) {
                result.inputTokens += a.inputTokens;
                result.outputTokens += a.outputTokens;
            }
            TestTemplate.Wrapped test = lr.reproduced() ? lr.finalTest() : lr.lastTest();
            if (test != null) {
                result.testCode = test.source();
                result.testClass = test.fqcn();
                String pkgPath = test.pkg().isEmpty() ? "" : test.pkg().replace('.', '/') + "/";
                result.testPath = (pack.testRoot.isEmpty() ? "" : pack.testRoot + "/") + pkgPath + test.className() + ".java";
                result.patch = PatchBuilder.newFile(result.testPath, result.testCode);
                result.runCommand = runCommand(p, test);
            }
            if (lr.reproduced()) {
                result.verdict = "REPRODUCED";
                result.reason = lr.attempts().get(lr.attempts().size() - 1).summary;
                sink.step("loop", "done", "reproduced in " + lr.attempts().size() + " attempt(s)");
            } else {
                result.verdict = "NOT_REPRODUCED";
                AttemptRecord last = lr.attempts().isEmpty() ? null : lr.attempts().get(lr.attempts().size() - 1);
                result.reason = last == null ? "no attempts" : last.summary;
                result.missing = whatIsMissing(clues, last, r);
                sink.step("loop", "failed", "not reproduced: " + result.missing);
            }
            result.totalMillis += System.currentTimeMillis() - start;
            return result;
        } finally {
            ix.cleanup();
        }
    }

    private static String describe(Clues clues, RetrievalResult r) {
        String t = switch (r.reportType()) {
            case STACK_TRACE -> "has a stack trace";
            case NAMES_CODE -> "names code";
            case NATURAL_LANGUAGE -> "natural language only";
        };
        List<String> bits = new ArrayList<>(List.of(t));
        if (!clues.exceptionTypes().isEmpty()) bits.add("exception " + String.join("/", clues.exceptionTypes()));
        if (clues.expected() != null) bits.add("expected value found");
        if (!clues.quoted().isEmpty()) bits.add(clues.quoted().size() + " quoted input(s)");
        if (r.repoMapUsed()) bits.add("used repo map");
        return String.join(", ", bits);
    }

    static String runCommand(ProjectInfo p, TestTemplate.Wrapped t) {
        return switch (p.buildTool()) {
            case "maven" -> "mvn test -Dtest=" + t.className();
            case "gradle" -> "./gradlew test --tests " + t.fqcn();
            case "defects4j" -> "defects4j test -t " + t.fqcn();
            default -> "run " + t.fqcn() + " with your test runner";
        };
    }

    static String whatIsMissing(Clues clues, AttemptRecord last, RetrievalResult r) {
        List<String> m = new ArrayList<>();
        if (clues.quoted().isEmpty()) m.add("the report has no example input");
        if (clues.expected() == null && clues.exceptionTypes().isEmpty()) m.add("it doesn't say what the correct result is");
        if (r.reportType() == io.bugrepro.retrieval.ReportType.NATURAL_LANGUAGE && r.entryPaths().isEmpty()) {
            m.add("it names no code, and no clear entry point was found");
        }
        if (last != null && "PASSED".equals(last.outcome)) m.add("the tests written never triggered the bug");
        if (last != null && "COMPILE_ERROR".equals(last.outcome)) m.add("the model kept writing code that doesn't compile");
        if (m.isEmpty()) m.add("the tests failed, but never with the symptom the report describes");
        return String.join("; ", m);
    }

    static void deleteQuietly(Path dir) {
        if (dir == null || !Files.exists(dir)) return;
        try (Stream<Path> s = Files.walk(dir)) {
            s.sorted(Comparator.reverseOrder()).forEach(f -> {
                try {
                    Files.deleteIfExists(f);
                } catch (IOException ignored) {
                    // best effort
                }
            });
        } catch (IOException ignored) {
            // best effort
        }
    }

    static String shortText(String s) { return Text.truncate(s, 300); }
}
