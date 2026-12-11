package io.bugrepro.llm;

public record ChatResult(String text, int inputTokens, int outputTokens, long millis, boolean cached) {}
