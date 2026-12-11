package io.bugrepro.core;

import io.bugrepro.llm.ChatMessage;
import io.bugrepro.llm.ChatModel;
import io.bugrepro.llm.ChatOptions;
import io.bugrepro.llm.ChatResult;

import java.util.ArrayList;
import java.util.List;

/** Returns prepared replies in order, and records the prompts it was given. */
final class FakeChatModel implements ChatModel {

    private final List<String> replies;
    final List<String> prompts = new ArrayList<>();
    private int next;

    FakeChatModel(List<String> replies) {
        this.replies = replies;
    }

    @Override
    public ChatResult chat(List<ChatMessage> messages, ChatOptions options) {
        prompts.add(messages.get(messages.size() - 1).content());
        String reply = replies.get(Math.min(next++, replies.size() - 1));
        return new ChatResult(reply, 100, 50, 1, false);
    }

    @Override public String id() { return "fake::model"; }
    @Override public int contextTokens() { return 16_000; }
}
