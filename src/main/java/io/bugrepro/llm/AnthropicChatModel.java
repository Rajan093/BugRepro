package io.bugrepro.llm;

import com.anthropic.client.AnthropicClient;
import com.anthropic.client.okhttp.AnthropicOkHttpClient;
import com.anthropic.errors.AnthropicServiceException;
import com.anthropic.models.beta.AnthropicBeta;
import com.anthropic.models.beta.messages.BetaMessage;
import com.anthropic.models.messages.Message;
import com.anthropic.models.messages.MessageCreateParams;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Claude through the official Anthropic Java SDK.
 * Newer models get server-side refusal fallbacks ("default" routing) through the beta endpoint.
 */
public final class AnthropicChatModel implements ChatModel {

    /** Models that accept the server-side "fallbacks" parameter. */
    private static final Set<String> FALLBACK_MODELS = Set.of(
            "claude-fable-5-2", "claude-fable-5-1", "claude-opus-5-5", "claude-opus-5", "claude-sonnet-5-5");

    private final AnthropicClient client;
    private final String model;

    public AnthropicChatModel(String apiKey, String model) {
        this.client = AnthropicOkHttpClient.builder().apiKey(apiKey).build();
        this.model = model;
    }

    public static List<String> listModels(String apiKey) {
        AnthropicClient c = AnthropicOkHttpClient.builder().apiKey(apiKey).build();
        List<String> ids = new ArrayList<>();
        c.models().list().autoPager().forEach(m -> ids.add(m.id()));
        return ids;
    }

    @Override
    public ChatResult chat(List<ChatMessage> messages, ChatOptions options) {
        StringBuilder system = new StringBuilder();
        List<ChatMessage> turns = new ArrayList<>();
        for (ChatMessage m : messages) {
            if (m.role().equals("system")) system.append(m.content()).append("\n\n");
            else turns.add(m);
        }
        long start = System.currentTimeMillis();
        try {
            if (FALLBACK_MODELS.contains(model)) {
                var b = com.anthropic.models.beta.messages.MessageCreateParams.builder()
                        .model(model)
                        .maxTokens(Math.max(options.maxTokens(), 16000L))
                        .fallbacksDefault()
                        .addBeta(AnthropicBeta.SERVER_SIDE_FALLBACK_2026_07_01);
                if (!system.isEmpty()) b.system(system.toString().strip());
                for (ChatMessage t : turns) {
                    if (t.role().equals("user")) b.addUserMessage(t.content());
                    else b.addAssistantMessage(t.content());
                }
                BetaMessage msg = client.beta().messages().create(b.build());
                if (msg.stopReason().map(r -> r.toString().equalsIgnoreCase("refusal")).orElse(false)) {
                    throw new LlmException("Claude declined this request", 400);
                }
                StringBuilder text = new StringBuilder();
                msg.content().forEach(block -> block.text().ifPresent(t -> text.append(t.text())));
                return new ChatResult(text.toString(), (int) msg.usage().inputTokens(),
                        (int) msg.usage().outputTokens(), System.currentTimeMillis() - start, false);
            }
            var b = MessageCreateParams.builder()
                    .model(model)
                    .maxTokens(Math.max(options.maxTokens(), 16000L));
            if (!system.isEmpty()) b.system(system.toString().strip());
            for (ChatMessage t : turns) {
                if (t.role().equals("user")) b.addUserMessage(t.content());
                else b.addAssistantMessage(t.content());
            }
            Message msg = client.messages().create(b.build());
            StringBuilder text = new StringBuilder();
            msg.content().forEach(block -> block.text().ifPresent(t -> text.append(t.text())));
            return new ChatResult(text.toString(), (int) msg.usage().inputTokens(),
                    (int) msg.usage().outputTokens(), System.currentTimeMillis() - start, false);
        } catch (AnthropicServiceException e) {
            throw new LlmException("Anthropic API error " + e.statusCode() + ": " + e.getMessage(), e.statusCode());
        }
    }

    @Override
    public String id() { return "anthropic::" + model; }

    @Override
    public int contextTokens() { return 200_000; }

    @Override
    public boolean remote() { return true; }
}
