package com.faqplatform.plugin.llm.openai;

import com.faqplatform.core.model.FaqHit;
import com.faqplatform.core.model.LlmCompletion;
import com.faqplatform.core.model.LlmRequest;
import com.faqplatform.core.model.LlmTurn;
import com.faqplatform.core.model.LlmUsage;
import com.faqplatform.core.spi.LlmPlugin;
import com.faqplatform.core.spi.TenantLlmConfigStore;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;

/**
 * OpenAI 兼容协议的生成插件。
 *
 * <p>只依赖 JDK 的 HttpClient，不引入厂商 SDK：切换 DeepSeek / Qwen / 豆包 / 本地 vLLM
 * 只改 {@code faq.plugin.llm.openai.base-url} 与 {@code model}。回答一律走 SSE 流式接口，
 * 非流式调用由 {@link #generate} 聚合增量实现，两条路径共用同一段提示词构造逻辑。</p>
 *
 * <p>失败一律抛 {@link IllegalStateException}，由 Pipeline 捕获后降级为兜底答案——
 * 插件不自行返回「抱歉」，避免兜底话术出现两套。</p>
 */
public class OpenAiLlmPlugin implements LlmPlugin {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static final Logger log = LoggerFactory.getLogger(OpenAiLlmPlugin.class);

    private final OpenAiLlmProperties properties;
    private final HttpClient httpClient;
    private final URI endpoint;
    /** 租户自有模型；为空表示所有租户都走平台默认配置。用 Provider 延迟解析，避免装配顺序敏感。 */
    private final ObjectProvider<TenantLlmConfigStore> overrideStore;

    public OpenAiLlmPlugin(OpenAiLlmProperties properties) {
        this(properties, null);
    }

    public OpenAiLlmPlugin(OpenAiLlmProperties properties, ObjectProvider<TenantLlmConfigStore> overrideStore) {
        this.properties = properties;
        this.overrideStore = overrideStore;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(Math.max(500, properties.connectTimeoutMs())))
                .build();
        this.endpoint = URI.create(resolveEndpoint(properties.baseUrl()));
    }

    /** 允许 base-url 直接写到 {@code /chat/completions}，也允许只写到版本段。 */
    private static String resolveEndpoint(String baseUrl) {
        String base = baseUrl == null || baseUrl.isBlank() ? "https://api.openai.com/v1" : baseUrl.trim();
        while (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        return base.endsWith("/chat/completions") ? base : base + "/chat/completions";
    }

    @Override
    public String name() {
        return "llm-openai";
    }

    @Override
    public int order() {
        // 生成插件目前只有这一种；数值留小，未来接入本地推理时可排在它前面
        return 10;
    }

    @Override
    public boolean enabled() {
        return properties.enabled();
    }

    /** 平台默认关闭时，只要租户配置了自有模型，这个插件对该租户仍然可用。 */
    @Override
    public boolean availableFor(Long tenantId) {
        return enabled() || tenantConfigured(tenantId);
    }

    @Override
    public boolean tenantConfigured(Long tenantId) {
        return overrideFor(tenantId) != null;
    }

    @Override
    public boolean streaming() {
        return true;
    }

    @Override
    public String generate(LlmRequest request) {
        return complete(request, null).text();
    }

    @Override
    public void generateStream(LlmRequest request, java.util.function.Consumer<String> onDelta) {
        complete(request, onDelta);
    }

    /**
     * 生成并解析用量：流末尾服务端会单独发一条只带 {@code usage} 的 chunk，
     * 请求里已通过 {@code stream_options.include_usage} 打开。用量缺失时返回 null。
     */
    @Override
    public LlmCompletion complete(LlmRequest request, java.util.function.Consumer<String> onDelta) {
        TenantLlmConfigStore.LlmOverride override = overrideFor(request.tenantId());
        String payload = buildPayload(request, override == null ? properties.model() : override.model())
                .toString();
        String apiKey = override == null
                        || override.apiKey() == null
                        || override.apiKey().isBlank()
                ? properties.apiKey()
                : override.apiKey();
        URI target = override == null ? endpoint : URI.create(resolveEndpoint(override.baseUrl()));
        HttpRequest httpRequest = HttpRequest.newBuilder(target)
                .timeout(Duration.ofMillis(properties.timeoutMs()))
                .header("Content-Type", "application/json")
                .header("Accept", "text/event-stream")
                .header("Authorization", "Bearer " + apiKey)
                .POST(HttpRequest.BodyPublishers.ofString(payload, StandardCharsets.UTF_8))
                .build();
        HttpResponse<InputStream> response;
        long startedAt = System.currentTimeMillis();
        try {
            response = httpClient.send(httpRequest, HttpResponse.BodyHandlers.ofInputStream());
        } catch (IOException ex) {
            log.warn(
                    "[plugin=llm-openai][tenant={}] 调用模型服务失败 host={} connectTimeoutMs={} readTimeoutMs={} costMs={} err={}",
                    request.tenantId(),
                    target.getHost(),
                    properties.connectTimeoutMs(),
                    properties.timeoutMs(),
                    System.currentTimeMillis() - startedAt,
                    ex.getClass().getSimpleName(),
                    ex);
            throw new IllegalStateException("调用模型服务失败：" + ex.getMessage(), ex);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("调用模型服务被中断", ex);
        }
        if (response.statusCode() != 200) {
            log.warn(
                    "[plugin=llm-openai][tenant={}] 模型服务返回非 200 host={} status={} costMs={}",
                    request.tenantId(),
                    target.getHost(),
                    response.statusCode(),
                    System.currentTimeMillis() - startedAt);
            throw new IllegalStateException("模型服务返回 " + response.statusCode() + "：" + readBriefly(response.body()));
        }
        // 部分 OpenAI 兼容服务即使请求了 stream 也直接回整段 JSON，不能只按 SSE 解析。
        String contentType = response.headers().firstValue("Content-Type").orElse("");
        if (contentType.contains("application/json") && !contentType.contains("text/event-stream")) {
            return readJsonCompletion(response.body(), onDelta);
        }
        StringBuilder answer = new StringBuilder();
        LlmUsage usage = readStream(response.body(), delta -> {
            answer.append(delta);
            if (onDelta != null) {
                onDelta.accept(delta);
            }
        });
        return new LlmCompletion(answer.toString(), usage);
    }

    /** 非流式回包：从 choices[0].message.content 取整段答案，并解析 usage。 */
    private LlmCompletion readJsonCompletion(InputStream body, java.util.function.Consumer<String> onDelta) {
        try (InputStream in = body) {
            JsonNode root = MAPPER.readTree(in.readAllBytes());
            String content =
                    root.path("choices").path(0).path("message").path("content").asText("");
            if (onDelta != null && !content.isEmpty()) {
                onDelta.accept(content);
            }
            return new LlmCompletion(content, usageOf(root.path("usage")));
        } catch (IOException ex) {
            throw new IllegalStateException("读取模型响应失败：" + ex.getMessage(), ex);
        }
    }

    private static LlmUsage usageOf(JsonNode reported) {
        if (!reported.isObject()) {
            return null;
        }
        return new LlmUsage(
                reported.hasNonNull("prompt_tokens")
                        ? reported.get("prompt_tokens").asInt()
                        : null,
                reported.hasNonNull("completion_tokens")
                        ? reported.get("completion_tokens").asInt()
                        : null);
    }

    /**
     * 解析 SSE：只处理 {@code data:} 行，遇到 {@code [DONE]} 结束。
     *
     * @return 流中带回的用量；没有则为 null
     */
    private LlmUsage readStream(InputStream body, java.util.function.Consumer<String> onDelta) {
        LlmUsage usage = null;
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(body, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (!line.startsWith("data:")) {
                    continue;
                }
                String data = line.substring(5).trim();
                if (data.isEmpty() || "[DONE]".equals(data)) {
                    continue;
                }
                JsonNode node = MAPPER.readTree(data);
                JsonNode delta = node.path("choices").path(0).path("delta").path("content");
                if (delta.isTextual() && !delta.asText().isEmpty()) {
                    onDelta.accept(delta.asText());
                }
                JsonNode reported = node.path("usage");
                if (reported.isObject()) {
                    usage = usageOf(reported);
                }
            }
        } catch (IOException ex) {
            throw new IllegalStateException("读取模型流式响应失败：" + ex.getMessage(), ex);
        }
        return usage;
    }

    private static String readBriefly(InputStream body) {
        try (InputStream in = body) {
            byte[] buffer = new byte[512];
            int read = in.read(buffer);
            return read <= 0 ? "" : new String(buffer, 0, read, StandardCharsets.UTF_8);
        } catch (IOException ex) {
            return "";
        }
    }

    /** 取租户覆盖；租户模块未装配或读库失败时回落到平台默认，不因配置查询把生成打挂。 */
    private TenantLlmConfigStore.LlmOverride overrideFor(Long tenantId) {
        if (overrideStore == null || tenantId == null) {
            return null;
        }
        try {
            TenantLlmConfigStore store = overrideStore.getIfAvailable();
            return store == null ? null : store.findOverride(tenantId).orElse(null);
        } catch (RuntimeException ex) {
            return null;
        }
    }

    /**
     * 构造请求体。消息顺序：system（提示词 + 参考资料）→ 历史问答 → 当前问题。
     * 参考资料放在 system 里而不是当前问题里，是为了让模型把它当约束而不是对话内容。
     */
    ObjectNode buildPayload(LlmRequest request) {
        return buildPayload(request, properties.model());
    }

    ObjectNode buildPayload(LlmRequest request, String model) {
        ObjectNode root = MAPPER.createObjectNode();
        root.put("model", model);
        root.put("stream", true);
        if (properties.reportUsage()) {
            // 流式默认不回传用量，需要显式打开；末尾会多一条只带 usage 的 chunk
            root.putObject("stream_options").put("include_usage", true);
        }
        root.put("temperature", properties.temperature());
        root.put("max_tokens", request.maxTokens() > 0 ? request.maxTokens() : properties.maxTokens());

        ArrayNode messages = root.putArray("messages");
        ObjectNode system = messages.addObject();
        system.put("role", "system");
        system.put("content", systemMessage(request));

        for (LlmTurn turn : request.history()) {
            if (turn == null || turn.question() == null || turn.answer() == null) {
                continue;
            }
            messages.addObject().put("role", "user").put("content", turn.question());
            messages.addObject()
                    .put("role", "assistant")
                    .put("content", truncate(turn.answer(), properties.historyChars()));
        }
        messages.addObject().put("role", "user").put("content", request.question());
        return root;
    }

    private String systemMessage(LlmRequest request) {
        String base = request.systemPrompt() != null && !request.systemPrompt().isBlank()
                ? request.systemPrompt()
                : configuredSystemPrompt();
        List<FaqHit> context = request.context();
        if (context.isEmpty()) {
            return base;
        }
        StringBuilder builder = new StringBuilder(base).append("\n\n参考资料：");
        int count = 0;
        for (FaqHit hit : context) {
            if (count >= properties.maxContextItems()) {
                break;
            }
            builder.append("\n")
                    .append(count + 1)
                    .append(". 问：")
                    .append(hit.question())
                    .append("\n   答：")
                    .append(truncate(hit.answer(), properties.maxContextChars()));
            count++;
        }
        return builder.toString();
    }

    /** 配置为空（yml 用环境变量占位且未设值）时用内置默认，避免提示词整体为空。 */
    private String configuredSystemPrompt() {
        String configured = properties.systemPrompt();
        return configured == null || configured.isBlank() ? OpenAiLlmProperties.DEFAULT_SYSTEM_PROMPT : configured;
    }

    private static String truncate(String text, int max) {
        if (text == null) {
            return "";
        }
        return text.length() <= max ? text : text.substring(0, max);
    }
}
