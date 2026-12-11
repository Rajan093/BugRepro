package io.bugrepro.llm;

import io.bugrepro.util.Json;
import io.bugrepro.util.Text;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/** Same model + same prompt returns the saved answer: re-running an eval costs nothing and repeats exactly. */
public final class CachingChatModel implements ChatModel {

    private final ChatModel inner;
    private final Path dir;

    public CachingChatModel(ChatModel inner, Path dir) {
        this.inner = inner;
        this.dir = dir;
    }

    @Override
    public ChatResult chat(List<ChatMessage> messages, ChatOptions options) {
        String key = Text.sha256(inner.id() + "|" + options + "|" + Json.write(messages));
        Path file = dir.resolve(key.substring(0, 2)).resolve(key + ".json");
        try {
            if (Files.exists(file)) {
                ChatResult r = Json.read(Files.readString(file), ChatResult.class);
                return new ChatResult(r.text(), r.inputTokens(), r.outputTokens(), r.millis(), true);
            }
        } catch (Exception ignored) {
            // fall through to a live call
        }
        ChatResult r = inner.chat(messages, options);
        try {
            Files.createDirectories(file.getParent());
            Files.writeString(file, Json.write(r));
        } catch (Exception ignored) {
            // cache is best effort
        }
        return r;
    }

    @Override public String id() { return inner.id(); }
    @Override public int contextTokens() { return inner.contextTokens(); }
    @Override public boolean remote() { return inner.remote(); }
}
