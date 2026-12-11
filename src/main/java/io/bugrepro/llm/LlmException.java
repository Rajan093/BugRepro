package io.bugrepro.llm;

public class LlmException extends RuntimeException {
    private final int status;

    public LlmException(String message, int status) {
        super(message);
        this.status = status;
    }

    public int status() { return status; }

    /** Rate limits, server errors and network errors are worth retrying. */
    public boolean retryable() { return status == 0 || status == 429 || status >= 500; }
}
