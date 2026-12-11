package io.bugrepro.core;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class FailureReasonTest {

    private static RunResult run(String verdict, String reason, String... outcomes) {
        RunResult r = new RunResult();
        r.verdict = verdict;
        r.reason = reason;
        int n = 1;
        for (String o : outcomes) {
            AttemptRecord a = new AttemptRecord();
            a.n = n++;
            a.outcome = o;
            a.summary = reason;
            r.attempts.add(a);
        }
        return r;
    }

    @Test
    void reproducedHasNoFailure() {
        assertNull(FailureReason.of(run("REPRODUCED", "ok", "REPRODUCED")));
        assertNull(FailureReason.of(run(null, null)));
    }

    @Test
    void modelErrorsAreNamedByStatus() {
        assertEquals("Rate limited", FailureReason.of(run("NOT_REPRODUCED", "openrouter HTTP 429: busy", "LLM_ERROR")));
        assertEquals("No credits", FailureReason.of(run("NOT_REPRODUCED", "deepseek HTTP 402: no credits", "LLM_ERROR")));
        assertEquals("API key rejected", FailureReason.of(run("NOT_REPRODUCED", "openrouter HTTP 401: bad key", "LLM_ERROR")));
        assertEquals("Rate limited", FailureReason.of(run("NOT_REPRODUCED", "openrouter returned HTTP 429: {...}", "LLM_ERROR")));
        assertEquals("Network error", FailureReason.of(run("NOT_REPRODUCED", "request to local failed: Connection refused", "LLM_ERROR")));
    }

    @Test
    void lastAttemptDecidesTestFailures() {
        assertEquals("Bug not triggered", FailureReason.of(run("NOT_REPRODUCED", "passes", "COMPILE_ERROR", "PASSED")));
        assertEquals("Test didn't compile", FailureReason.of(run("NOT_REPRODUCED", "x", "PASSED", "COMPILE_ERROR")));
        assertEquals("Failed for another reason", FailureReason.of(run("NOT_REPRODUCED", "x", "WRONG_FAILURE")));
    }

    @Test
    void runLevelErrors() {
        assertEquals("Repo couldn't be built", FailureReason.of(run("SETUP_ERROR", "mvn failed")));
        assertEquals("Couldn't clone the repo", FailureReason.of(run("SETUP_ERROR", "git clone failed: fatal: could not read Username")));
        assertEquals("Interrupted", FailureReason.of(run("ERROR", "Interrupted: the app restarted")));
    }
}
