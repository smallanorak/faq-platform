package com.faqplatform.plugin.vector;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * OpenAI 兼容 {@code /embeddings} 客户端，只用 JDK 自带的 {@link HttpClient}，不引入厂商 SDK。
 *
 * <p>同一套协议换模型只改 {@code base-url} 与 {@code model}：OpenAI、DeepSeek、Qwen、豆包，
 * 以及本地 bge / Ollama 暴露的 OpenAI 兼容端点都能接。</p>
 */
public class VectorEmbeddingClient {

    private static final ObjectMapper JSON = new ObjectMapper();

    private final HttpClient http;
    private final URI endpoint;
    private final String model;
    private final String apiKey;
    private final Duration timeout;

    public VectorEmbeddingClient(String baseUrl, String apiKey, String model, int timeoutMs) {
        this.endpoint = URI.create(resolveEndpoint(baseUrl));
        this.model = model;
        this.apiKey = apiKey == null ? "" : apiKey;
        this.timeout = Duration.ofMillis(timeoutMs);
        this.http = HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(Math.min(5000, timeoutMs)))
                .build();
    }

    /** 允许 base-url 直接写到 {@code /embeddings}，也允许只写到版本段。 */
    private static String resolveEndpoint(String baseUrl) {
        String base = baseUrl == null || baseUrl.isBlank() ? "https://api.openai.com/v1" : baseUrl.trim();
        while (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        return base.endsWith("/embeddings") ? base : base + "/embeddings";
    }

    /** 单条向量化。 */
    public float[] embed(String text) {
        List<float[]> vectors = embedMany(List.of(text));
        return vectors.isEmpty() ? new float[0] : vectors.get(0);
    }

    /** 批量向量化，按 {@code batchSize} 分批请求，返回顺序与输入一致。 */
    public List<float[]> embedBatch(List<String> texts, int batchSize) {
        List<float[]> result = new ArrayList<>(texts.size());
        int safeBatch = Math.max(1, batchSize);
        for (int from = 0; from < texts.size(); from += safeBatch) {
            result.addAll(embedMany(texts.subList(from, Math.min(from + safeBatch, texts.size()))));
        }
        return result;
    }

    private List<float[]> embedMany(List<String> texts) {
        ObjectNode body = JSON.createObjectNode();
        body.put("model", model);
        ArrayNode input = body.putArray("input");
        texts.forEach(input::add);

        HttpRequest.Builder builder =
                HttpRequest.newBuilder(endpoint).timeout(timeout).header("Content-Type", "application/json");
        if (!apiKey.isBlank()) {
            builder.header("Authorization", "Bearer " + apiKey);
        }
        HttpRequest request = builder.POST(HttpRequest.BodyPublishers.ofString(body.toString(), StandardCharsets.UTF_8))
                .build();

        HttpResponse<String> response;
        try {
            response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (IOException ex) {
            throw new IllegalStateException("调用 embedding 服务失败：" + ex.getMessage(), ex);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("调用 embedding 服务被中断", ex);
        }
        if (response.statusCode() != 200) {
            throw new IllegalStateException("embedding 服务返回 " + response.statusCode() + "：" + brief(response.body()));
        }
        try {
            List<float[]> vectors = new ArrayList<>(texts.size());
            for (JsonNode item : JSON.readTree(response.body()).path("data")) {
                vectors.add(toFloatArray(item.path("embedding")));
            }
            return vectors;
        } catch (IOException ex) {
            throw new IllegalStateException("解析 embedding 响应失败：" + ex.getMessage(), ex);
        }
    }

    private static float[] toFloatArray(JsonNode node) {
        float[] vector = new float[node.size()];
        for (int i = 0; i < node.size(); i++) {
            vector[i] = (float) node.get(i).asDouble();
        }
        return vector;
    }

    private static String brief(String body) {
        if (body == null) {
            return "";
        }
        return body.length() <= 512 ? body : body.substring(0, 512);
    }
}
