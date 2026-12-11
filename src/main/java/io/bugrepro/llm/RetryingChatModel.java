package io.bugrepro.llm;

import java.util.List;

/** Retries rate limits, server errors and network failures with backoff. */
public final class RetryingChatModel implements ChatModel {

    private final ChatModel inner;
    private final int maxTries;

    public RetryingChatModel(ChatModel inner, int maxTries) {
        this.inner = inner;
        this.maxTries = maxTries;
    }

    @Override
    public ChatResult chat(List<ChatMessage> messages, ChatOptions options) {
        LlmException last = null;
        for (int i = 0; i < maxTries; i++) {
            try {
                return inner.chat(messages, options);
            } catch (LlmException e) {
                last = e;
                if (!e.retryable()) throw e;
                try {
                    Thread.sleep(2000L * (1L << i));
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    throw e;
                }
            }
        }
        throw last;
    }

    @Override public String id() { return inner.id(); }
    @Override public int contextTokens() { return inner.contextTokens(); }
    @Override public boolean remote() { return inner.remote(); }
}
