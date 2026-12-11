package io.bugrepro.core;

import io.bugrepro.github.GitHubClient;
import io.bugrepro.github.Issue;
import io.bugrepro.llm.ChatModel;
import io.bugrepro.sandbox.ProjectInfo;
import io.bugrepro.sandbox.ProjectPreparer;
import io.bugrepro.sandbox.RunContainer;
import io.bugrepro.sandbox.SandboxException;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

/** A full run from a repo + issue: sandbox, clone, build, cut network, reproduce, clean up. */
public final class Pipeline {

    /**
     * @param repo      a public GitHub URL, or "examples/name" for a bundled demo project
     * @param issueUrl  a GitHub issue URL (optional when issueText is given)
     * @param keys      API keys sent by the browser in demo mode (never stored)
     */
    public record RunRequest(String runId, String repo, String issueUrl, String issueText, String model,
                             String mode, int maxAttempts, Map<String, String> keys) {}

    private final AppContext app;
    private final ProjectPreparer preparer = new ProjectPreparer();

    Pipeline(AppContext app) {
        this.app = app;
    }

    public RunResult run(RunRequest req, EventSink sink) {
        long start = System.currentTimeMillis();
        RunResult result = new RunResult();
        result.runId = req.runId();
        result.repo = req.repo();
        result.issueUrl = req.issueUrl();
        result.mode = req.mode() == null ? "agent" : req.mode();
        result.createdAt = start;
        result.status = "RUNNING";

        ChatModel model;
        Issue issue;
        try {
            if (!app.repoAllowed(req.repo())) throw new IllegalArgumentException("this repo is not on the demo's allowlist");
            model = app.providers.chatModel(req.model(), req.keys());
            result.model = model.id();
            if (model.remote()) sink.log("Note: this model is hosted, so code snippets are sent to its provider.");
            sink.step("issue-fetch", "running", "loading the issue");
            issue = loadIssue(req);
            result.issueTitle = issue.title();
            sink.step("issue-fetch", "done", issue.title());
        } catch (Exception e) {
            return fail(result, "ERROR", e.getMessage(), sink, start);
        }

        try (RunContainer c = RunContainer.start(req.runId())) {
            sink.step("prepare", "running", "cloning and building in a fresh sandbox");
            String dir = "/work/repo";
            if (req.repo().startsWith("examples/")) {
                Path local = app.examplesDir.resolve(req.repo().substring("examples/".length())).normalize();
                if (!local.startsWith(app.examplesDir) || !Files.isDirectory(local)) {
                    throw new IllegalArgumentException("no such example: " + req.repo());
                }
                c.exec("mkdir -p /work", java.time.Duration.ofSeconds(20));
                c.copyIn(local, dir);
            } else {
                GitHubClient.RepoRef ref = GitHubClient.parseRepo(req.repo());
                preparer.clone(c, ref.cloneUrl(), null, dir, sink::log);
            }
            ProjectInfo p = preparer.prepare(c, dir, sink::log);
            sink.step("prepare", "done", p.buildTool() + ", JDK " + p.javaVersion() + ", JUnit " + p.junit());

            c.disconnectNetwork();
            sink.log("sandbox network disconnected; generated tests run offline");

            app.session.reproduce(c, p, issue, model, "single".equals(result.mode) ? AgentLoop.Mode.SINGLE : AgentLoop.Mode.AGENT,
                    req.maxAttempts() <= 0 ? 5 : req.maxAttempts(), result, sink);
            result.status = "DONE";
            result.totalMillis = System.currentTimeMillis() - start;
            return result;
        } catch (SandboxException e) {
            return fail(result, "SETUP_ERROR", e.getMessage(), sink, start);
        } catch (Exception e) {
            return fail(result, "ERROR", e.getClass().getSimpleName() + ": " + e.getMessage(), sink, start);
        }
    }

    private Issue loadIssue(RunRequest req) {
        if (req.issueUrl() != null && !req.issueUrl().isBlank()) {
            if (!GitHubClient.isIssueUrl(req.issueUrl())) throw new IllegalArgumentException("not a GitHub issue URL: " + req.issueUrl());
            return new GitHubClient().fetchIssue(req.issueUrl());
        }
        if (req.issueText() != null && !req.issueText().isBlank()) return Issue.fromText(req.issueText());
        throw new IllegalArgumentException("give an issue URL or paste the issue text");
    }

    private static RunResult fail(RunResult r, String verdict, String msg, EventSink sink, long start) {
        r.status = "FAILED";
        r.verdict = verdict;
        r.reason = msg;
        r.totalMillis = System.currentTimeMillis() - start;
        sink.step("error", "failed", msg);
        return r;
    }
}
