package io.bugrepro.core;

/** One generate-and-run attempt. outcome: REPRODUCED, COMPILE_ERROR, PASSED, WRONG_FAILURE, NO_TESTS, TIMEOUT, FLAKY, LLM_ERROR. */
public class AttemptRecord {
    public int n;
    public String outcome;
    public String summary;
    public String code;
    public String failureType;
    public int inputTokens;
    public int outputTokens;
    public long llmMillis;
    public long runMillis;
    public boolean cached;
}
