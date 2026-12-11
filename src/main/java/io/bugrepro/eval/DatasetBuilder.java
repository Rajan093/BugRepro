package io.bugrepro.eval;

import io.bugrepro.core.AppContext;
import io.bugrepro.github.GitHubClient;
import io.bugrepro.github.Issue;
import io.bugrepro.sandbox.ProjectInfo;
import io.bugrepro.sandbox.ProjectPreparer;
import io.bugrepro.sandbox.RunContainer;
import io.bugrepro.sandbox.TestResult;
import io.bugrepro.sandbox.TestRunner;
import io.bugrepro.util.Text;

import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * `dataset add`: checks out the commit before the fix (buggy) and the fix commit, runs the test classes the fix
 * changed, and keeps the entry only if they fail on buggy and pass on fixed.
 */
public final class DatasetBuilder {

    private final AppContext app;
    private final ProjectPreparer preparer = new ProjectPreparer();
    private final TestRunner runner = new TestRunner();

    public DatasetBuilder(AppContext app) {
        this.app = app;
    }

    public DatasetEntry add(String repoUrl, int issueNumber, String fixCommit, Consumer<String> out) {
        GitHubClient.RepoRef ref = GitHubClient.parseRepo(repoUrl);
        Issue issue = new GitHubClient().fetchIssue(ref, issueNumber);
        DatasetEntry e = new DatasetEntry();
        e.id = ref.name() + "-" + issueNumber;
        e.repo = "https://github.com/" + ref.slug();
        e.issueUrl = issue.url();
        e.issueTitle = issue.title();
        e.issueBody = issue.body();
        e.addedAt = System.currentTimeMillis();
        out.accept("issue: " + issue.title());

        try (RunContainer c = RunContainer.start("dataset-" + Text.shortId())) {
            preparer.clone(c, ref.cloneUrl(), fixCommit, "/work/fixed", out);
            String info = c.exec("""
                    cd /work/fixed
                    echo "FIX=$(git rev-parse HEAD)"
                    echo "BUGGY=$(git rev-parse HEAD^)"
                    git diff --name-only HEAD^ HEAD | sed 's/^/FILE=/'
                    """, Duration.ofMinutes(1)).stdout();
            List<String> files = new ArrayList<>();
            for (String l : info.split("\n")) {
                if (l.startsWith("FIX=")) e.fixCommit = l.substring(4).trim();
                else if (l.startsWith("BUGGY=")) e.buggyCommit = l.substring(6).trim();
                else if (l.startsWith("FILE=")) files.add(l.substring(5).trim());
            }
            for (String f : files) {
                if (!f.endsWith(".java")) continue;
                if (f.contains("/src/test/") || f.startsWith("src/test/")) e.testFiles.add(f);
                else if (f.contains("src/main/java/")) {
                    e.modifiedClasses.add(f.substring(f.indexOf("src/main/java/") + 14, f.length() - 5).replace('/', '.'));
                }
            }
            if (e.testFiles.isEmpty()) {
                e.validationNote = "the fix commit changed no test files";
                return save(e, out);
            }
            // Buggy version with the fix's tests copied in.
            StringBuilder copy = new StringBuilder("set -e\ncp -r /work/fixed /work/repo\ncd /work/repo\ngit checkout -q "
                    + e.buggyCommit + "\n");
            for (String f : e.testFiles) {
                copy.append("mkdir -p \"$(dirname ").append(Text.shq(f)).append(")\"\n")
                        .append("git show ").append(e.fixCommit).append(":").append(Text.shq(f)).append(" > ").append(Text.shq(f)).append('\n');
            }
            var cr = c.exec(copy.toString(), Duration.ofMinutes(2));
            if (!cr.ok()) throw new IllegalStateException("could not prepare the buggy version: " + cr.combined());
            ProjectInfo buggy = preparer.prepare(c, "/work/repo", out);
            ProjectInfo fixed = preparer.prepare(c, "/work/fixed", out);
            boolean failsOnBuggy = false;
            boolean passesOnFixed = true;
            for (String f : e.testFiles) {
                String fq = f.substring(f.indexOf("/java/") + 6, f.length() - 5).replace('/', '.');
                TestResult b = runner.runExisting(c, buggy, fq, "/work/gen/v-b", Duration.ofMinutes(5));
                TestResult x = runner.runExisting(c, fixed, fq, "/work/gen/v-f", Duration.ofMinutes(5));
                out.accept("  " + fq + ": buggy " + b.status() + ", fixed " + x.status());
                if (b.status() == TestResult.Status.FAILED) failsOnBuggy = true;
                if (x.status() != TestResult.Status.PASSED) passesOnFixed = false;
            }
            e.validated = failsOnBuggy && passesOnFixed;
            e.validationNote = e.validated ? "fix's tests fail on buggy and pass on fixed"
                    : "fails on buggy: " + failsOnBuggy + ", passes on fixed: " + passesOnFixed;
        } catch (Exception ex) {
            e.validationNote = "validation error: " + Text.truncate(ex.getMessage(), 500);
        }
        return save(e, out);
    }

    private DatasetEntry save(DatasetEntry e, Consumer<String> out) {
        Path file = app.evalDir.resolve("datasets/github.json");
        List<DatasetEntry> all = DatasetEntry.load(file);
        all.removeIf(x -> x.id.equals(e.id));
        all.add(e);
        DatasetEntry.save(file, all);
        out.accept(e.id + ": " + (e.validated ? "VALID" : "NOT VALID") + " - " + e.validationNote);
        return e;
    }
}
