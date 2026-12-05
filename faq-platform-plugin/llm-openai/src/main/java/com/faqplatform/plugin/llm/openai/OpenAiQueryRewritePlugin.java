package com.faqplatform.plugin.llm.openai;

import com.faqplatform.core.model.LlmTurn;
import com.faqplatform.core.spi.QueryRewritePlugin;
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
import java.util.List;

/**
 * 多轮改写插件：把含指代、省略的当前问题，结合会话历史改写成完整独立的查询。
 *
 * <p>与生成插件共用同一套 OpenAI 兼容配置（base-url / api-key / model），但走独立的
 * 非流式调用与改写提示词。失败抛 {@link IllegalStateException}，由 Pipeline 捕获后
 * 沿用原问题——改写是增强项，不应让问答失败。</p>
 */
public class OpenAiQueryRewritePlugin implements QueryRewritePlugin {

    private static final ObjectMapper JSON = new ObjectMapper();

    private static final String REWRITE_PROMPT =
            "你是对话改写助手。请根据对话历史，把用户当前的问题改写成一句独立、完整的问题，"
                    + "补全其中的指代与省略。只输出改写后的问题本身，不要解释，不要加任何前缀或标点外的内容。";

    private final OpenAiLlmProperties properties;
    private final HttpClient http;
    private final URI endpoint;

    public OpenAiQueryRewritePlugin(OpenAiLlmProperties properties) {
        this.properties = properties;
        this.http = HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(Math.min(5000, properties.timeoutMs())))
                .build();
        this.endpoint = URI.create(resolveEndpoint(properties.baseUrl()));
    }

    static String resolveEndpoint(String baseUrl) {
        String base = baseUrl == null || baseUrl.isBlank() ? "https://api.openai.com/v1" : baseUrl.trim();
        while (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        return base.endsWith("/chat/completions") ? base : base + "/chat/completions";
    }

    @Override
    public String name() {
        return "query-rewrite-openai";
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
    public String rewrite(long tenantId, String question, List<LlmTurn> history) {
        ObjectNode body = JSON.createObjectNode();
        body.put("model", properties.model());
        body.put("stream", false);
        body.put("temperature", 0);
        ArrayNode messages = body.putArray("messages");
        messages.addObject().put("role", "system").put("content", REWRITE_PROMPT);
        if (history != null) {
            for (LlmTurn turn : history) {
                messages.addObject().put("role", "user").put("content", turn.question());
                messages.addObject().put("role", "assistant").put("content", turn.answer());
            }
        }
        messages.addObject()
                .put("role", "user")
                .put("content", "当前问题：" + (question == null ? "" : question));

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
            throw new IllegalStateException("调用改写服务失败：" + ex.getMessage(), ex);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("调用改写服务被中断", ex);
        }
        if (response.statusCode() != 200) {
            throw new IllegalStateException("改写服务返回 " + response.statusCode());
        }
        try {
            JsonNode content = JSON.readTree(response.body())
                    .path("choices")
                    .path(0)
                    .path("message")
                    .path("content");
            return content.isMissingNode() ? null : content.asText().trim();
        } catch (IOException ex) {
            throw new IllegalStateException("解析改写响应失败：" + ex.getMessage(), ex);
        }
    }
}
