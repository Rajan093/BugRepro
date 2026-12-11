package io.bugrepro.llm;

import com.fasterxml.jackson.databind.JsonNode;
import io.bugrepro.store.SettingsStore;
import io.bugrepro.util.Json;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Knows every provider, lists their models, and builds chat/embedding models from an id like "provider::model".
 * Local models (Docker Model Runner) are always available; hosted ones appear once a key is set.
 */
public final class ProviderRegistry {

    public record Provider(String id, String label, String kind, String baseUrl) {}

    public record ModelInfo(String id, String provider, String label, boolean remote) {}

    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();

    private final SettingsStore settings;
    private final Path cacheDir;

    public ProviderRegistry(SettingsStore settings, Path cacheDir) {
        this.settings = settings;
        this.cacheDir = cacheDir;
    }

    public static String localUrl() {
        String v = System.getenv("BUGREPRO_LOCAL_LLM_URL");
        return v == null || v.isBlank() ? "http://host.docker.internal:12434/engines/v1" : v;
    }

    public List<Provider> providers() {
        String customUrl = settings.get("custom.baseUrl");
        List<Provider> list = new ArrayList<>(List.of(
                new Provider("local", "Local (Docker Model Runner)", "openai", localUrl()),
                new Provider("deepseek", "DeepSeek", "openai", "https://api.deepseek.com/v1"),
                new Provider("openrouter", "OpenRouter", "openai", "https://openrouter.ai/api/v1"),
                new Provider("anthropic", "Anthropic (Claude)", "anthropic", "https://api.anthropic.com")));
        if (customUrl != null && !customUrl.isBlank()) {
            list.add(new Provider("custom", "Custom OpenAI-compatible", "openai", customUrl));
        }
        return list;
    }

    public Provider provider(String id) {
        return providers().stream().filter(p -> p.id().equals(id)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("unknown provider: " + id));
    }

    private String keyFor(String provider, Map<String, String> overrides) {
        if (overrides != null && overrides.get(provider) != null && !overrides.get(provider).isBlank()) {
            return overrides.get(provider);
        }
        return settings.key(provider);
    }

    /** Models from every provider that is reachable (local) or has a key. */
    public List<ModelInfo> listModels(Map<String, String> keyOverrides) {
        List<ModelInfo> out = new ArrayList<>();
        for (Provider p : providers()) {
            boolean local = p.id().equals("local");
            String key = keyFor(p.id(), keyOverrides);
            if (!local && key == null) continue;
            try {
                List<String> ids = p.kind().equals("anthropic")
                        ? AnthropicChatModel.listModels(key)
                        : openAiModels(p.baseUrl(), key);
                for (String m : ids) {
                    if (m.toLowerCase().contains("embed")) continue;
                    out.add(new ModelInfo(p.id() + "::" + m, p.id(), p.label() + " · " + m, !local));
                }
            } catch (Exception e) {
                // provider unreachable or key rejected: skip it
            }
        }
        return out;
    }

    private static List<String> openAiModels(String baseUrl, String key) throws Exception {
        HttpRequest.Builder req = HttpRequest.newBuilder(URI.create(trim(baseUrl) + "/models"))
                .timeout(Duration.ofSeconds(20)).GET();
        if (key != null) req.header("Authorization", "Bearer " + key);
        HttpResponse<String> resp = HTTP.send(req.build(), HttpResponse.BodyHandlers.ofString());
        if (resp.statusCode() >= 400) throw new IllegalStateException("HTTP " + resp.statusCode());
        List<String> ids = new ArrayList<>();
        for (JsonNode n : Json.MAPPER.readTree(resp.body()).path("data")) ids.add(n.path("id").asText());
        return ids;
    }

    private static String trim(String url) {
        return url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
    }

    /** Builds a chat model with retries and an on-disk answer cache. */
    public ChatModel chatModel(String fullId, Map<String, String> keyOverrides) {
        String id = fullId == null || fullId.isBlank() ? defaultLocalChatModelId() : fullId;
        int sep = id.indexOf("::");
        if (sep < 0) throw new IllegalArgumentException("model id must look like provider::model, got " + id);
        String providerId = id.substring(0, sep);
        String model = id.substring(sep + 2);
        Provider p = provider(providerId);
        String key = keyFor(providerId, keyOverrides);
        if (!providerId.equals("local") && key == null) {
            throw new IllegalArgumentException("no API key set for " + p.label());
        }
        ChatModel base = p.kind().equals("anthropic")
                ? new AnthropicChatModel(key, model)
                : new OpenAiCompatibleChatModel(providerId, p.baseUrl(), key, model,
                        providerId.equals("local") ? localContextTokens() : 64_000, !providerId.equals("local"));
        return new CachingChatModel(new RetryingChatModel(base, 4), cacheDir.resolve("llm-cache"));
    }

    public static int localContextTokens() {
        String v = System.getenv("BUGREPRO_LOCAL_CONTEXT");
        return v == null ? 16_384 : Integer.parseInt(v);
    }

    public String defaultLocalChatModelId() {
        String env = System.getenv("BUGREPRO_LOCAL_MODEL");
        if (env != null && !env.isBlank()) return "local::" + env;
        try {
            for (String m : openAiModels(localUrl(), null)) {
                if (!m.toLowerCase().contains("embed")) return "local::" + m;
            }
        } catch (Exception ignored) {
            // fall through
        }
        throw new IllegalStateException("no local chat model found at " + localUrl()
                + " (is Docker Model Runner enabled and a model pulled?)");
    }

    /** The helper model (repo-map pick) is always the local one, so it never costs money. */
    public ChatModel helperModel() {
        try {
            return chatModel(defaultLocalChatModelId(), Map.of());
        } catch (Exception e) {
            return null;
        }
    }

    /** Local embedding model, or null when none is available (retrieval then skips embeddings). */
    public EmbeddingModel embedder() {
        String env = System.getenv("BUGREPRO_EMBED_MODEL");
        try {
            String model = env;
            if (model == null || model.isBlank()) {
                model = openAiModels(localUrl(), null).stream()
                        .filter(m -> m.toLowerCase().contains("embed")).findFirst().orElse(null);
            }
            return model == null ? null : new OpenAiCompatibleEmbedder("local", localUrl(), null, model);
        } catch (Exception e) {
            return null;
        }
    }
}
