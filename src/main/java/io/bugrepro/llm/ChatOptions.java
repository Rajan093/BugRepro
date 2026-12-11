package io.bugrepro.llm;

/** maxTokens caps the reply; temperature is ignored by providers that don't accept it. */
public record ChatOptions(int maxTokens, double temperature) {
    public static ChatOptions defaults() { return new ChatOptions(2048, 0.0); }
}
