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
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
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
 * <p>多网关：主用 {@code base-url} 加 {@code fallbacks} 备用列表，按顺序尝试。可重试的失败
 * （连接失败、超时、401/403/404/408/429、5xx）切下一个；不可重试的失败（400/413/422 等请求本身
 * 有问题）直接失败，避免把同一个坏请求在每个网关上重放。已经向调用方输出过内容时不切换，
 * 否则同一段回答会被两个网关拼接。</p>
 *
 * <p>失败一律抛 {@link IllegalStateException}，由 Pipeline 捕获后降级为兜底答案——
 * 插件不自行返回「抱歉」，避免兜底话术出现两套。</p>
 */
public class OpenAiLlmPlugin implements LlmPlugin {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static final Logger log = LoggerFactory.getLogger(OpenAiLlmPlugin.class);

    private final OpenAiLlmProperties properties;
    private final HttpClient httpClient;
    /** 主用 + 备用，顺序即尝试顺序；租户自有模型不走这条链。 */
    private final List<Target> targets;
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
        this.targets = buildTargets(properties);
    }

    /**
     * 主用在前、备用在后；{@code base-url} 为空的条目跳过，方便 yml 用环境变量占位。
     * 备用的 key / model 留空时继承主用，少写重复配置。
     */
    private static List<Target> buildTargets(OpenAiLlmProperties properties) {
        List<Target> list = new ArrayList<>();
        addTarget(list, "primary", properties.baseUrl(), properties.apiKey(), properties.model());
        List<OpenAiLlmProperties.Endpoint> fallbacks =
                properties.fallbacks() == null ? List.of() : properties.fallbacks();
        int index = 0;
        for (OpenAiLlmProperties.Endpoint endpoint : fallbacks) {
            if (endpoint == null
                    || endpoint.baseUrl() == null
                    || endpoint.baseUrl().isBlank()) {
                continue;
            }
            index++;
            addTarget(
                    list,
                    "fallback#" + index,
                    endpoint.baseUrl(),
                    blankTo(endpoint.apiKey(), properties.apiKey()),
                    blankTo(endpoint.model(), properties.model()));
        }
        return List.copyOf(list);
    }

    private static void addTarget(List<Target> list, String role, String baseUrl, String apiKey, String model) {
        if (baseUrl == null || baseUrl.isBlank()) {
            return;
        }
        list.add(new Target(URI.create(resolveEndpoint(baseUrl)), apiKey == null ? "" : apiKey, model, role));
    }

    private static String blankTo(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value;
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
    public void generateStream(LlmRequest request, Consumer<String> onDelta) {
        complete(request, onDelta);
    }

    /**
     * 生成并解析用量：流末尾服务端会单独发一条只带 {@code usage} 的 chunk，
     * 请求里已通过 {@code stream_options.include_usage} 打开。用量缺失时返回 null。
     */
    @Override
    public LlmCompletion complete(LlmRequest request, Consumer<String> onDelta) {
        TenantLlmConfigStore.LlmOverride override = overrideFor(request.tenantId());
        if (override != null) {
            // 租户自有模型只走它自己：失败不能悄悄换到平台网关，口径与计费都对不上
            Target tenantTarget = new Target(
                    URI.create(resolveEndpoint(override.baseUrl())),
                    blankTo(override.apiKey(), properties.apiKey()),
                    blankTo(override.model(), properties.model()),
                    "tenant");
            try {
                return attempt(tenantTarget, request, onDelta);
            } catch (AttemptFailure ex) {
                throw new IllegalStateException(ex.getMessage(), ex);
            }
        }
        if (targets.isEmpty()) {
            throw new IllegalStateException("未配置可用的模型网关：请设置 faq.plugin.llm.openai.base-url");
        }
        List<String> failures = new ArrayList<>();
        for (Target target : targets) {
            int[] emitted = {0};
            Consumer<String> counting = delta -> {
                if (delta != null) {
                    emitted[0] += delta.length();
                }
                if (onDelta != null) {
                    onDelta.accept(delta);
                }
            };
            try {
                LlmCompletion completion = attempt(target, request, counting);
                if (!"primary".equals(target.role())) {
                    log.info(
                            "[plugin=llm-openai][tenant={}] 主用网关不可用，已切到 {} host={}",
                            request.tenantId(),
                            target.role(),
                            target.uri().getHost());
                }
                return completion;
            } catch (AttemptFailure ex) {
                failures.add(target.role() + "@" + target.uri().getHost() + "=" + ex.getMessage());
                if (emitted[0] > 0) {
                    throw new IllegalStateException("已输出部分内容，不再切换备用网关（" + target.role() + "）：" + ex.getMessage(), ex);
                }
                if (!ex.retryable()) {
                    throw new IllegalStateException(ex.getMessage(), ex);
                }
            }
        }
        throw new IllegalStateException("所有模型网关均不可用：" + String.join("; ", failures));
    }

    /** 单次调用：发请求、读响应。失败统一包装成带「是否可切换」标记的异常。 */
    private LlmCompletion attempt(Target target, LlmRequest request, Consumer<String> onDelta) {
        String payload = buildPayload(request, target.model()).toString();
        HttpRequest httpRequest = HttpRequest.newBuilder(target.uri())
                .timeout(Duration.ofMillis(properties.timeoutMs()))
                .header("Content-Type", "application/json")
                .header("Accept", "text/event-stream")
                .header("Authorization", "Bearer " + target.apiKey())
                .POST(HttpRequest.BodyPublishers.ofString(payload, StandardCharsets.UTF_8))
                .build();
        HttpResponse<InputStream> response;
        long startedAt = System.currentTimeMillis();
        try {
            response = httpClient.send(httpRequest, HttpResponse.BodyHandlers.ofInputStream());
        } catch (IOException ex) {
            log.warn(
                    "[plugin=llm-openai][tenant={}] 调用模型服务失败 role={} host={} connectTimeoutMs={} readTimeoutMs={} costMs={} err={}",
                    request.tenantId(),
                    target.role(),
                    target.uri().getHost(),
                    properties.connectTimeoutMs(),
                    properties.timeoutMs(),
                    System.currentTimeMillis() - startedAt,
                    ex.getClass().getSimpleName(),
                    ex);
            throw new AttemptFailure(true, "调用模型服务失败：" + ex.getClass().getSimpleName() + " " + ex.getMessage(), ex);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new AttemptFailure(false, "调用模型服务被中断", ex);
        }
        int status = response.statusCode();
        if (status != 200) {
            String brief = readBriefly(response.body());
            log.warn(
                    "[plugin=llm-openai][tenant={}] 模型服务返回非 200 role={} host={} status={} costMs={} body={}",
                    request.tenantId(),
                    target.role(),
                    target.uri().getHost(),
                    status,
                    System.currentTimeMillis() - startedAt,
                    brief);
            throw new AttemptFailure(retryableStatus(status), "模型服务返回 " + status + "：" + brief);
        }
        // 部分 OpenAI 兼容服务即使请求了 stream 也直接回整段 JSON，不能只按 SSE 解析。
        String contentType = response.headers().firstValue("Content-Type").orElse("");
        if (contentType.contains("application/json") && !contentType.contains("text/event-stream")) {
            return readJsonCompletion(response.body(), onDelta);
        }
        StringBuilder answer = new StringBuilder();
        LlmUsage usage = readStream(response.body(), delta -> {
            answer.append(delta);
            // 非流式调用方（/qa/ask 等一次性答复）不传 onDelta，这里不能空指针打断整段生成
            if (onDelta != null) {
                onDelta.accept(delta);
            }
        });
        return new LlmCompletion(answer.toString(), usage);
    }

    /**
     * 是否值得换下一个网关：鉴权、限流、网关侧 5xx 都是「换个后端可能就好了」；
     * 400/413/422 说明请求本身不合法，换谁都一样，直接失败更快也更省。
     */
    private static boolean retryableStatus(int status) {
        return status == 401
                || status == 403
                || status == 404
                || status == 408
                || status == 425
                || status == 429
                || status >= 500;
    }

    /** 非流式回包：从 choices[0].message.content 取整段答案，并解析 usage。 */
    private LlmCompletion readJsonCompletion(InputStream body, Consumer<String> onDelta) {
        try (InputStream in = body) {
            JsonNode root = MAPPER.readTree(in.readAllBytes());
            String content =
                    root.path("choices").path(0).path("message").path("content").asText("");
            if (onDelta != null && !content.isEmpty()) {
                onDelta.accept(content);
            }
            return new LlmCompletion(content, usageOf(root.path("usage")));
        } catch (IOException ex) {
            throw new AttemptFailure(true, "读取模型响应失败：" + ex.getMessage(), ex);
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
    private LlmUsage readStream(InputStream body, Consumer<String> onDelta) {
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
            throw new AttemptFailure(true, "读取模型流式响应失败：" + ex.getMessage(), ex);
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

    private record Target(URI uri, String apiKey, String model, String role) {}

    /** 单次调用失败；{@code retryable} 决定是否换下一个网关。 */
    private static final class AttemptFailure extends RuntimeException {

        private final boolean retryable;

        private AttemptFailure(boolean retryable, String message) {
            this(retryable, message, null);
        }

        private AttemptFailure(boolean retryable, String message, Throwable cause) {
            super(message, cause);
            this.retryable = retryable;
        }

        private boolean retryable() {
            return retryable;
        }
    }
}
