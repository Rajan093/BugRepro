package io.bugrepro.llm;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class FriendlyErrorTest {

    @Test
    void rateLimitIsExplainedWithoutRawJson() {
        String body = "{\"error\":{\"message\":\"Provider returned error\",\"code\":429,"
                + "\"metadata\":{\"raw\":\"some-model:free is temporarily rate-limited upstream.\"}}}";
        String msg = OpenAiCompatibleChatModel.friendlyError(429, body);
        assertTrue(msg.contains("busy"), msg);
        assertTrue(msg.contains("temporarily rate-limited"), msg);
        assertFalse(msg.contains("{"), msg);
    }

    @Test
    void rejectedKeyPointsToSettings() {
        assertTrue(OpenAiCompatibleChatModel.friendlyError(401, "{\"error\":{\"message\":\"No auth\"}}").contains("Settings"));
    }

    @Test
    void nonJsonBodyIsKeptShort() {
        String msg = OpenAiCompatibleChatModel.friendlyError(502, "x".repeat(1000));
        assertTrue(msg.length() < 400, msg);
    }
}
