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
import java.util.ArrayList;
import java.util.List;

/** Embeddings through an OpenAI-compatible /embeddings endpoint. */
public final class OpenAiCompatibleEmbedder implements EmbeddingModel {

    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(20)).build();
    private static final int MAX_CHARS = 1500;

    private final String providerId;
    private final String baseUrl;
    private final String apiKey;
    private final String model;

    public OpenAiCompatibleEmbedder(String providerId, String baseUrl, String apiKey, String model) {
        this.providerId = providerId;
        this.baseUrl = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        this.apiKey = apiKey;
        this.model = model;
    }

    @Override
    public List<float[]> embed(List<String> texts) {
        List<float[]> out = new ArrayList<>();
        for (int i = 0; i < texts.size(); i += 16) {
            out.addAll(batch(texts.subList(i, Math.min(texts.size(), i + 16))));
        }
        return out;
    }

    private List<float[]> batch(List<String> texts) {
        ObjectNode body = Json.MAPPER.createObjectNode();
        body.put("model", model);
        ArrayNode input = body.putArray("input");
        texts.forEach(t -> input.add(t.length() > MAX_CHARS ? t.substring(0, MAX_CHARS) : t));
        HttpRequest.Builder req = HttpRequest.newBuilder(URI.create(baseUrl + "/embeddings"))
                .timeout(Duration.ofMinutes(5))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(Json.write(body)));
        if (apiKey != null && !apiKey.isBlank()) req.header("Authorization", "Bearer " + apiKey);
        try {
            HttpResponse<String> resp = HTTP.send(req.build(), HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() >= 400) {
                throw new LlmException("embeddings HTTP " + resp.statusCode() + ": " + Text.truncate(resp.body(), 300),
                        resp.statusCode());
            }
            JsonNode data = Json.MAPPER.readTree(resp.body()).path("data");
            float[][] vectors = new float[texts.size()][];
            for (JsonNode d : data) {
                JsonNode emb = d.path("embedding");
                float[] v = new float[emb.size()];
                for (int i = 0; i < v.length; i++) v[i] = (float) emb.get(i).asDouble();
                vectors[d.path("index").asInt()] = normalize(v);
            }
            List<float[]> list = new ArrayList<>();
            for (float[] v : vectors) list.add(v == null ? new float[0] : v);
            return list;
        } catch (LlmException e) {
            throw e;
        } catch (Exception e) {
            throw new LlmException("embeddings request failed: " + e.getMessage(), 0);
        }
    }

    private static float[] normalize(float[] v) {
        double n = 0;
        for (float x : v) n += x * x;
        n = Math.sqrt(n);
        if (n == 0) return v;
        for (int i = 0; i < v.length; i++) v[i] = (float) (v[i] / n);
        return v;
    }

    @Override
    public String id() { return providerId + "::" + model; }
}
