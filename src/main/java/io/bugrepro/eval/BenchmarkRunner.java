package io.bugrepro.eval;

import io.bugrepro.core.AgentLoop;
import io.bugrepro.core.AppContext;
import io.bugrepro.core.AttemptRecord;
import io.bugrepro.core.EventSink;
import io.bugrepro.core.RunResult;
import io.bugrepro.github.Issue;
import io.bugrepro.llm.ChatModel;
import io.bugrepro.sandbox.ProjectInfo;
import io.bugrepro.sandbox.ProjectPreparer;
import io.bugrepro.sandbox.RunContainer;
import io.bugrepro.sandbox.SandboxException;
import io.bugrepro.sandbox.TestResult;
import io.bugrepro.sandbox.TestRunner;
import io.bugrepro.util.Json;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Benchmark runs: reproduce each bug with the fixed version hidden, then score the test against the fixed version.
 * Results go to eval/results/<label>/<bug>.json (resumable) and into run history (Results page links).
 */
public final class BenchmarkRunner {

    private final AppContext app;
    private final ProjectPreparer preparer = new ProjectPreparer();
    private final TestRunner runner = new TestRunner();

    public BenchmarkRunner(AppContext app) {
        this.app = app;
    }

    public static String label(String set, String project, String mode, String modelId) {
        String m = modelId.substring(modelId.indexOf("::") + 2).replaceAll(".*/", "").replaceAll("[^A-Za-z0-9.-]", "_");
        return (set + "-" + (project == null ? "" : project + "-") + mode + "-" + m).toLowerCase();
    }

    // ---------------- Defects4J ----------------

    public List<String> defects4jBugIds(String pid) {
        try (RunContainer c = RunContainer.start("bids-" + System.currentTimeMillis())) {
            String out = c.exec("defects4j bids -p " + pid, Duration.ofMinutes(2)).stdout();
            List<String> ids = new ArrayList<>();
            for (String l : out.split("\n")) if (l.trim().matches("\\d+")) ids.add(l.trim());
            return ids;
        }
    }

    public void runDefects4j(String pid, List<String> bids, String mode, String modelId, int maxAttempts,
                             boolean force, Consumer<String> out) {
        ChatModel model = app.providers.chatModel(modelId, Map.of());
        String label = label("defects4j", pid, mode, model.id());
        Path dir = app.evalDir.resolve("results").resolve(label);
        ReportFetcher reports = new ReportFetcher(app.evalDir.resolve("reports"));
        out.accept("label: " + label + " (" + bids.size() + " bugs)");
        for (String bid : bids) {
            String bugId = pid + "-" + bid;
            Path file = dir.resolve(bugId + ".json");
            if (!force && Files.exists(file)) {
                out.accept(bugId + ": already done, skipping");
                continue;
            }
            RunResult r = newResult(label, bugId, "defects4j:" + pid, mode, model.id());
            long start = System.currentTimeMillis();
            try (RunContainer c = RunContainer.start(r.runId)) {
                ProjectInfo buggy = preparer.prepareDefects4j(c, pid, bid + "b", "/work/repo");
                ProjectInfo fixed = preparer.prepareDefects4j(c, pid, bid + "f", "/work/fixed");
                List<String> triggers = preparer.defects4jList(c, bid + "b", "trigger");
                r.modifiedClasses = preparer.defects4jList(c, bid + "b", "modified");
                int removed = TriggerTestRemover.remove(c, "/work/repo", buggy.testDirs().get(0), triggers);
                String reportUrl = reportUrl(c, pid, bid);
                Issue issue = reports.fetch(bugId, reportUrl);
                r.issueUrl = reportUrl;
                r.issueTitle = issue.title();
                c.disconnectNetwork();
                out.accept(bugId + ": " + issue.title() + " (removed " + removed + " trigger tests)");
                app.session.reproduce(c, buggy, issue, model, agentMode(mode), maxAttempts, r, printer(bugId, out));
                score(c, fixed, r);
            } catch (SandboxException e) {
                r.verdict = "SETUP_ERROR";
                r.score = "SETUP_ERROR";
                r.reason = e.getMessage();
            } catch (Exception e) {
                r.verdict = "ERROR";
                r.score = "ERROR";
                r.reason = e.getClass().getSimpleName() + ": " + e.getMessage();
            }
            finish(r, start, file, out);
        }
    }

    private String reportUrl(RunContainer c, String pid, String bid) {
        String q = c.exec("defects4j query -p " + pid + " -q \"report.url\"", Duration.ofMinutes(2)).stdout();
        for (String l : q.split("\n")) {
            String[] parts = l.split(",", 2);
            if (parts.length == 2 && parts[0].trim().equals(bid)) return parts[1].trim().replace("\"", "");
        }
        throw new IllegalStateException("no bug report URL for " + pid + "-" + bid);
    }

    // ---------------- GitHub recent set ----------------

    public void runGithub(String mode, String modelId, int maxAttempts, boolean force, Consumer<String> out) {
        ChatModel model = app.providers.chatModel(modelId, Map.of());
        String label = label("github", null, mode, model.id());
        Path dir = app.evalDir.resolve("results").resolve(label);
        List<DatasetEntry> entries = DatasetEntry.load(app.evalDir.resolve("datasets/github.json"));
        out.accept("label: " + label + " (" + entries.size() + " bugs)");
        for (DatasetEntry e : entries) {
            if (!e.validated) {
                out.accept(e.id + ": not validated, skipping");
                continue;
            }
            Path file = dir.resolve(e.id + ".json");
            if (!force && Files.exists(file)) {
                out.accept(e.id + ": already done, skipping");
                continue;
            }
            RunResult r = newResult(label, e.id, e.repo, mode, model.id());
            r.issueUrl = e.issueUrl;
            r.issueTitle = e.issueTitle;
            r.modifiedClasses = e.modifiedClasses;
            long start = System.currentTimeMillis();
            try (RunContainer c = RunContainer.start(r.runId)) {
                String clone = io.bugrepro.github.GitHubClient.parseRepo(e.repo).cloneUrl();
                preparer.clone(c, clone, e.buggyCommit, "/work/repo", out);
                preparer.clone(c, clone, e.fixCommit, "/work/fixed", out);
                ProjectInfo buggy = preparer.prepare(c, "/work/repo", out);
                ProjectInfo fixed = preparer.prepare(c, "/work/fixed", out);
                c.exec("rm -rf /work/repo/.git", Duration.ofSeconds(60));
                c.disconnectNetwork();
                app.session.reproduce(c, buggy, new Issue(e.issueTitle, e.issueBody, e.issueUrl), model,
                        agentMode(mode), maxAttempts, r, printer(e.id, out));
                score(c, fixed, r);
            } catch (SandboxException ex) {
                r.verdict = "SETUP_ERROR";
                r.score = "SETUP_ERROR";
                r.reason = ex.getMessage();
            } catch (Exception ex) {
                r.verdict = "ERROR";
                r.score = "ERROR";
                r.reason = ex.getClass().getSimpleName() + ": " + ex.getMessage();
            }
            finish(r, start, file, out);
        }
    }

    // ---------------- shared ----------------

    /** Scores the final (or last) test against the fixed version. */
    private void score(RunContainer c, ProjectInfo fixed, RunResult r) {
        AttemptRecord last = r.attempts.isEmpty() ? null : r.attempts.get(r.attempts.size() - 1);
        if (r.testCode == null || last == null) {
            r.score = last != null && "LLM_ERROR".equals(last.outcome) ? "ERROR" : "COMPILE_ERROR";
            return;
        }
        String fq = r.testClass;
        int dot = fq.lastIndexOf('.');
        String pkg = dot > 0 ? fq.substring(0, dot) : "";
        String cls = dot > 0 ? fq.substring(dot + 1) : fq;
        TestResult onFixed = runner.run(c, fixed, pkg, cls, r.testCode, "/work/gen/fixed", Duration.ofSeconds(120));
        boolean passesOnFixed = onFixed.status() == TestResult.Status.PASSED;
        if ("REPRODUCED".equals(r.verdict)) {
            r.score = passesOnFixed ? "REPRODUCED" : "WRONG_REASON";
            return;
        }
        r.score = switch (last.outcome) {
            case "COMPILE_ERROR", "NO_TESTS" -> "COMPILE_ERROR";
            case "PASSED" -> "NOT_TRIGGERED";
            case "LLM_ERROR" -> "ERROR";
            default -> "WRONG_REASON";
        };
        r.validButRejected = ("WRONG_FAILURE".equals(last.outcome) || "FLAKY".equals(last.outcome)) && passesOnFixed;
    }

    private RunResult newResult(String label, String bugId, String repo, String mode, String model) {
        RunResult r = new RunResult();
        r.runId = (label + "-" + bugId).replaceAll("[^A-Za-z0-9_.-]", "-");
        r.setName = label;
        r.bugId = bugId;
        r.repo = repo;
        r.mode = mode;
        r.model = model;
        r.createdAt = System.currentTimeMillis();
        r.status = "RUNNING";
        return r;
    }

    private void finish(RunResult r, long start, Path file, Consumer<String> out) {
        r.status = "DONE";
        r.totalMillis = System.currentTimeMillis() - start;
        try {
            Files.createDirectories(file.getParent());
            Files.writeString(file, Json.write(r));
        } catch (Exception ex) {
            out.accept("could not write " + file + ": " + ex.getMessage());
        }
        app.store.save(r);
        out.accept(r.bugId + ": " + r.score + " (" + r.attempts.size() + " attempts, " + (r.totalMillis / 1000) + "s)"
                + (r.validButRejected ? " [valid test rejected by symptom check]" : "")
                + (r.reason != null && r.score != null && r.score.endsWith("ERROR") ? " - " + firstLine(r.reason) : ""));
    }

    private static String firstLine(String s) {
        int nl = s.indexOf('\n');
        return nl > 0 ? s.substring(0, nl) : s;
    }

    private static AgentLoop.Mode agentMode(String mode) {
        return "single".equals(mode) ? AgentLoop.Mode.SINGLE : AgentLoop.Mode.AGENT;
    }

    private static EventSink printer(String bugId, Consumer<String> out) {
        return e -> {
            Object type = e.get("type");
            if ("attempt".equals(type)) out.accept("  " + bugId + " attempt " + e.get("n") + ": " + e.get("outcome") + " - " + e.get("summary"));
            else if ("step".equals(type) && !"running".equals(e.get("status"))) out.accept("  " + bugId + " " + e.get("name") + ": " + e.get("detail"));
        };
    }
}
