package io.bugrepro.core;

import java.util.ArrayList;
import java.util.List;

/** Everything about one run; saved as JSON in history and in eval results. */
public class RunResult {
    public String runId;
    public String repo;
    public String revision;
    public String issueUrl;
    public String issueTitle;
    public String model;
    public String mode;               // agent | single
    public String status;             // QUEUED, RUNNING, DONE, FAILED
    public String verdict;            // REPRODUCED, NOT_REPRODUCED, SETUP_ERROR, ERROR
    public String reason;
    public String failure;            // short label for why it did not reproduce (FailureReason)
    public String missing;            // what the report lacks, when not reproduced
    public String testCode;
    public String testClass;
    public String testPath;
    public String runCommand;
    public String patch;
    public String buildTool;
    public String reportType;
    public List<String> seeds = new ArrayList<>();
    public List<String> rankedClasses = new ArrayList<>();
    public List<String> entryPaths = new ArrayList<>();
    public List<String> exampleTests = new ArrayList<>();
    public List<String> signalsSummary = new ArrayList<>();
    public boolean repoMapUsed;
    public int contextTokens;
    public String contextText;        // exactly what the model saw (first attempt)
    public int indexClasses;
    public int indexMethods;
    public int indexEdges;
    public List<AttemptRecord> attempts = new ArrayList<>();
    public int inputTokens;
    public int outputTokens;
    public long totalMillis;
    public long createdAt;

    // benchmark only
    public String setName;
    public String bugId;
    public String score;              // REPRODUCED, WRONG_REASON, NOT_TRIGGERED, COMPILE_ERROR, SETUP_ERROR, ERROR
    public boolean validButRejected;  // last test fails on buggy + passes on fixed, but the symptom check rejected it
    public List<String> modifiedClasses = new ArrayList<>();
}
