package io.bugrepro.core;

import io.bugrepro.llm.ChatMessage;
import io.bugrepro.llm.ChatModel;
import io.bugrepro.llm.ChatOptions;
import io.bugrepro.llm.ChatResult;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ReplyTokensTest {

    private static ChatModel model(boolean remote) {
        return new ChatModel() {
            public ChatResult chat(List<ChatMessage> messages, ChatOptions options) { throw new UnsupportedOperationException(); }
            public String id() { return remote ? "openrouter::x" : "local::x"; }
            public int contextTokens() { return 8000; }
            public boolean remote() { return remote; }
        };
    }

    @Test
    void localModelKeepsTheSmallCap() {
        assertEquals(1500, AgentLoop.maxReplyTokens(model(false)));
    }

    @Test
    void hostedModelsGetRoomToThinkBeforeWritingCode() {
        assertEquals(8000, AgentLoop.maxReplyTokens(model(true)));
    }
}
