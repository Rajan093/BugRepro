package io.bugrepro.llm;

import java.util.List;

public interface ChatModel {
    ChatResult chat(List<ChatMessage> messages, ChatOptions options);

    /** Full id, e.g. "local::hf.co/..." or "deepseek::deepseek-chat". */
    String id();

    /** Context window budget used to size prompts. */
    int contextTokens();

    /** True when calls send code to a third-party provider. */
    default boolean remote() { return false; }
}
