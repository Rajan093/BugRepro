package io.bugrepro.llm;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.bugrepro.util.Json;
import io.bugrepro.util.Text;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;

/** Any server speaking the OpenAI chat-completions format: Docker Model Runner, Ollama, DeepSeek, OpenRouter, vLLM. */
public final class OpenAiCompatibleChatModel implements ChatModel {

    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(20)).build();

    private final String providerId;
    private final String baseUrl;
    private final String apiKey;
    private final String model;
    private final int contextTokens;
    private final boolean remote;

    public OpenAiCompatibleChatModel(String providerId, String baseUrl, String apiKey, String model,
                                     int contextTokens, boolean remote) {
        this.providerId = providerId;
        this.baseUrl = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        this.apiKey = apiKey;
        this.model = model;
        this.contextTokens = contextTokens;
        this.remote = remote;
    }

    @Override
    public ChatResult chat(List<ChatMessage> messages, ChatOptions options) {
        ObjectNode body = Json.MAPPER.createObjectNode();
        body.put("model", model);
        body.put("max_tokens", options.maxTokens());
        body.put("temperature", options.temperature());
        body.put("stream", false);
        ArrayNode arr = body.putArray("messages");
        for (ChatMessage m : messages) {
            arr.addObject().put("role", m.role()).put("content", m.content());
        }
        HttpRequest.Builder req = HttpRequest.newBuilder(URI.create(baseUrl + "/chat/completions"))
                .timeout(Duration.ofMinutes(10))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(Json.write(body)));
        if (apiKey != null && !apiKey.isBlank()) {
            req.header("Authorization", "Bearer " + apiKey);
        }
        long start = System.currentTimeMillis();
        HttpResponse<String> resp;
        try {
            resp = HTTP.send(req.build(), HttpResponse.BodyHandlers.ofString());
        } catch (Exception e) {
            throw new LlmException("request to " + providerId + " failed: " + e.getMessage(), 0);
        }
        if (resp.statusCode() >= 400) {
            throw new LlmException(providerId + " " + friendlyError(resp.statusCode(), resp.body()), resp.statusCode());
        }
        try {
            JsonNode root = Json.MAPPER.readTree(resp.body());
            if (root.has("error")) {
                throw new LlmException(providerId + " " + friendlyError(root.path("error").path("code").asInt(502), resp.body()),
                        root.path("error").path("code").asInt(502));
            }
            JsonNode msg = root.path("choices").path(0).path("message");
            String text = msg.path("content").asText("");
            JsonNode usage = root.path("usage");
            return new ChatResult(text, usage.path("prompt_tokens").asInt(0),
                    usage.path("completion_tokens").asInt(0), System.currentTimeMillis() - start, false);
        } catch (LlmException e) {
            throw e;
        } catch (Exception e) {
            throw new LlmException("could not parse reply from " + providerId + ": " + e.getMessage(), 0);
        }
    }

    /** A short, readable message instead of the provider's raw JSON. */
    static String friendlyError(int status, String body) {
        String detail = "";
        try {
            JsonNode err = Json.MAPPER.readTree(body).path("error");
            detail = err.path("metadata").path("raw").asText(err.path("message").asText(""));
        } catch (Exception ignored) {
            detail = body == null ? "" : body;
        }
        String hint = switch (status) {
            case 401, 403 -> "the API key was rejected; check it in Settings";
            case 402 -> "the account has no credits for this model; pick a free model or add credits";
            case 404 -> "this model is not available any more; pick another one";
            case 429 -> "the model is busy (rate-limited); free models share a limit, so try again in a minute or pick another model";
            default -> status >= 500 ? "the provider had an error; try again or pick another model" : "request rejected";
        };
        return "HTTP " + status + ": " + hint + (detail.isBlank() ? "" : " (" + Text.truncate(detail.strip(), 200) + ")");
    }

    @Override
    public String id() { return providerId + "::" + model; }

    @Override
    public int contextTokens() { return contextTokens; }

    @Override
    public boolean remote() { return remote; }
}
