package com.faqplatform.plugin.rerank.openai;

import com.faqplatform.core.model.FaqHit;
import com.faqplatform.core.model.SearchRequest;
import com.faqplatform.core.spi.RerankPlugin;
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
import java.util.Comparator;
import java.util.List;

/**
 * OpenAI 兼容 embedding 服务的重排插件。
 *
 * <p>把 query 与每个候选的标准问题向量化后按余弦相似度重新排序，不改条数、不改内容，
 * 只替换 {@code score}。分数语义从召回分切换成语义相似度，仍落在 [0,1]，可继续被
 * Pipeline 的阈值裁决使用。</p>
 *
 * <p>失败抛 {@link IllegalStateException}，由 Pipeline 捕获后沿用原召回顺序——
 * 重排是增强步骤，不应让整次问答失败。</p>
 */
public class OpenAiRerankPlugin implements RerankPlugin {

    private static final ObjectMapper JSON = new ObjectMapper();

    private final OpenAiRerankProperties properties;
    private final HttpClient http;
    private final URI endpoint;

    public OpenAiRerankPlugin(OpenAiRerankProperties properties) {
        this.properties = properties;
        this.http = HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(Math.min(5000, properties.timeoutMs())))
                .build();
        this.endpoint = URI.create(resolveEndpoint(properties.baseUrl()));
    }

    /** 允许 base-url 直接写到 {@code /embeddings}，也允许只写到版本段。 */
    static String resolveEndpoint(String baseUrl) {
        String base = baseUrl == null || baseUrl.isBlank() ? "https://api.openai.com/v1" : baseUrl.trim();
        while (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        return base.endsWith("/embeddings") ? base : base + "/embeddings";
    }

    @Override
    public String name() {
        return "rerank-openai";
    }

    @Override
    public int order() {
        return 10;
    }

    @Override
    public boolean enabled() {
        return properties.enabled();
    }

    @Override
    public List<FaqHit> rerank(SearchRequest request, List<FaqHit> hits) {
        if (hits == null || hits.isEmpty()) {
            return List.of();
        }
        List<String> texts = new ArrayList<>(hits.size() + 1);
        texts.add(request.question() == null ? "" : request.question());
        for (FaqHit hit : hits) {
            texts.add(hit.question() == null ? "" : hit.question());
        }
        List<float[]> vectors = embed(texts);
        if (vectors.size() != texts.size()) {
            return hits;
        }
        float[] query = vectors.get(0);
        List<FaqHit> scored = new ArrayList<>(hits.size());
        for (int i = 0; i < hits.size(); i++) {
            scored.add(hits.get(i).withScore(round(cosine(query, vectors.get(i + 1)))));
        }
        scored.sort(Comparator.comparingDouble(FaqHit::score).reversed());
        return scored;
    }

    private List<float[]> embed(List<String> texts) {
        ObjectNode body = JSON.createObjectNode();
        body.put("model", properties.model());
        ArrayNode input = body.putArray("input");
        texts.forEach(input::add);

        HttpRequest.Builder builder = HttpRequest.newBuilder(endpoint)
                .timeout(Duration.ofMillis(properties.timeoutMs()))
                .header("Content-Type", "application/json");
        if (!properties.apiKey().isBlank()) {
            builder.header("Authorization", "Bearer " + properties.apiKey());
        }
        HttpRequest request = builder
                .POST(HttpRequest.BodyPublishers.ofString(body.toString(), StandardCharsets.UTF_8))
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
            throw new IllegalStateException("embedding 服务返回 " + response.statusCode());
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

    static double cosine(float[] left, float[] right) {
        if (left == null || right == null || left.length == 0 || left.length != right.length) {
            return 0;
        }
        double dot = 0;
        double leftNorm = 0;
        double rightNorm = 0;
        for (int i = 0; i < left.length; i++) {
            dot += (double) left[i] * right[i];
            leftNorm += (double) left[i] * left[i];
            rightNorm += (double) right[i] * right[i];
        }
        if (leftNorm <= 0 || rightNorm <= 0) {
            return 0;
        }
        return dot / (Math.sqrt(leftNorm) * Math.sqrt(rightNorm));
    }

    static double round(double value) {
        return Math.round(value * 1000D) / 1000D;
    }
}
