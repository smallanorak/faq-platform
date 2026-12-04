package com.faqplatform.client;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.faqplatform.client.internal.AskPayload;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HexFormat;
import java.util.UUID;

/**
 * FAQ Platform 开放接口客户端。
 *
 * <h3>最小用法</h3>
 * <pre>{@code
 * try (FaqClient client = FaqClient.builder()
 *         .baseUrl("https://faq.example.com")
 *         .appId("crm-portal")
 *         .appSecret(secret)
 *         .build()) {
 *     AskResult r = client.ask("怎么重置密码");
 *     if (r.fallback()) {
 *         // 没召回，这条会自动进管理台的「未命中待办」
 *     }
 *     client.feedback(r.traceId(), null, true, "答案有帮助");
 * }
 * }</pre>
 *
 * <h3>三个容易做错的地方</h3>
 * <ol>
 *   <li><b>重试要换 nonce，但不能换 Idempotency-Key。</b>nonce 换了才不会撞
 *       {@code AUTH403}；幂等键保持不变，服务端才把重发识别成同一个操作，
 *       而不是重复记一次调用。</li>
 *   <li><b>body 只序列化一次。</b>签名和发送必须用同一个字符串。任何「先签名、
 *       再让 JSON 库重新格式化」的写法都会验签失败。</li>
 *   <li><b>重试判定看业务码，不看 HTTP 状态。</b>{@code IDEMPOTENT409}（409）必须
 *       重试，{@code TENANT429}（429）不能重试 —— 只看状态码两条都会判断反。</li>
 * </ol>
 *
 * <p>线程安全：{@code FaqClient} 内部只持有不可变配置和一条共享的
 * {@link HttpClient}（自带连接池），可以多线程共用一个实例。</p>
 */
public final class FaqClient implements AutoCloseable {

    /** 提问端点。 */
    public static final String PATH_ASK = "/openapi/v1/qa/ask";

    /** 反馈端点。 */
    public static final String PATH_FEEDBACK = "/openapi/v1/qa/feedback";

    private static final String CODE_OK = "OK";
    private static final String HEADER_IDEMPOTENCY = "Idempotency-Key";
    private static final int MAX_DETAIL_LENGTH = 200;

    private final String baseUrl;
    private final String appId;
    private final String appSecret;
    private final HttpClient http;
    private final ObjectMapper mapper;
    private final Duration requestTimeout;
    private final int maxAttempts;
    private final long backoffMillis;

    private FaqClient(Builder b) {
        this.baseUrl = normalizeBaseUrl(b.baseUrl);
        this.appId = b.appId;
        this.appSecret = b.appSecret;
        this.requestTimeout = b.requestTimeout;
        this.maxAttempts = Math.max(1, b.maxAttempts);
        this.backoffMillis = Math.max(0L, b.backoffMillis);
        this.mapper = b.mapper != null ? b.mapper : defaultMapper();
        // 整个客户端复用一个 HttpClient：它内部维护连接池，每次请求新建会抵消复用
        this.http = HttpClient.newBuilder()
                .connectTimeout(b.requestTimeout)
                .version(HttpClient.Version.HTTP_1_1)
                .build();
    }

    public static Builder builder() {
        return new Builder();
    }

    // ==================== 公开 API ====================

    /** 提问，自动生成幂等键（适合一次性的、不需要业务侧去重的调用）。 */
    public AskResult ask(String question) {
        return ask(question, null);
    }

    /**
     * 提问。
     *
     * @param question       用户原话，非空
     * @param idempotencyKey 幂等键，1–64 位 {@code [A-Za-z0-9._:-]}；
     *                       传 {@code null} 表示自动生成。同一个键在服务端幂等窗口内
     *                       只会真正处理一次，重试也共用这个键
     * @return 解析后的结果，{@code hits} 永不为 {@code null}
     */
    public AskResult ask(String question, String idempotencyKey) {
        if (question == null || question.isBlank()) {
            throw new FaqException("PARAM400", 400, "question 不能为空", false);
        }
        String key = isBlank(idempotencyKey) ? newIdempotencyKey("ask") : idempotencyKey;

        ObjectNode payload = mapper.createObjectNode();
        payload.put("question", question);
        String body = writeJson(payload);

        JsonNode root = execute(PATH_ASK, body, key);
        JsonNode data = root.get("data");
        if (data == null || data.isNull()) {
            throw new FaqException("BAD_RESPONSE", 200, "响应缺少 data 字段", false);
        }
        try {
            AskPayload p = mapper.treeToValue(data, AskPayload.class);
            String traceId = p.traceId() != null ? p.traceId() : textOrNull(root, "traceId");
            return new AskResult(p.source(), p.answer(), traceId,
                    p.costMs() == null ? 0L : p.costMs(), p.hits());
        } catch (IOException e) {
            throw new FaqException("BAD_RESPONSE", 200, "响应结构无法解析：" + e.getMessage(), false, e);
        }
    }

    /** 提交反馈，自动生成幂等键。 */
    public void feedback(String traceId, Long faqId, boolean useful, String remark) {
        feedback(traceId, faqId, useful, remark, null);
    }

    /**
     * 提交反馈。
     *
     * @param traceId        提问返回的追踪号；为空时服务端无法把反馈关联到具体问答，
     *                       只会记一条孤立反馈
     * @param faqId          命中的 FAQ 主键；没命中就传 {@code null}
     * @param useful         答案是否有用
     * @param remark         备注，可为空
     * @param idempotencyKey 幂等键，避免用户连点把负反馈放大成多条统计
     */
    public void feedback(String traceId, Long faqId, boolean useful, String remark, String idempotencyKey) {
        String key = isBlank(idempotencyKey) ? newIdempotencyKey("fb") : idempotencyKey;

        ObjectNode payload = mapper.createObjectNode();
        payload.put("useful", useful);
        if (!isBlank(traceId)) {
            payload.put("traceId", traceId);
        }
        if (faqId != null && faqId > 0) {
            payload.put("faqId", faqId);
        }
        if (!isBlank(remark)) {
            payload.put("remark", remark);
        }
        execute(PATH_FEEDBACK, writeJson(payload), key);
    }

    @Override
    public void close() {
        // JDK 17 的 HttpClient 没有 close()（21 起有）。这里做能力探测，
        // 跑在 21+ 上能真正释放连接池，跑在 17 上什么也不做。
        if (http instanceof AutoCloseable closeable) {
            try {
                closeable.close();
            } catch (Exception ignored) {
                // 关闭失败不影响调用方，忽略
            }
        }
    }

    // ==================== 请求与重试 ====================

    private JsonNode execute(String path, String body, String idempotencyKey) {
        FaqException last = null;

        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            // 每次尝试都换 nonce 与 timestamp：nonce 是一次性防重放凭证，
            // 复用会被判 AUTH403；时间戳重取是为了重试跨过 300 秒容差。
            String timestamp = String.valueOf(System.currentTimeMillis());
            String nonce = UUID.randomUUID().toString().replace("-", "");
            String signature = sign(path, timestamp, nonce, body);

            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(baseUrl + path))
                    .timeout(requestTimeout)
                    .header("Content-Type", "application/json; charset=utf-8")
                    .header("X-App-Id", appId)
                    .header("X-Timestamp", timestamp)
                    .header("X-Nonce", nonce)
                    .header("X-Signature", signature)
                    // 幂等键跨重试保持不变，这是「重试」与「幂等」能同时成立的前提
                    .header(HEADER_IDEMPOTENCY, idempotencyKey)
                    .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                    .build();

            try {
                HttpResponse<String> response = http.send(request,
                        HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
                String raw = response.body() == null ? "" : response.body();
                JsonNode root = readJsonOrNull(raw);
                String code = root == null ? null : textOrNull(root, "code");

                if (response.statusCode() / 100 == 2 && CODE_OK.equals(code)) {
                    return root;
                }

                String effectiveCode = code != null ? code : "HTTP_" + response.statusCode();
                String message = root == null ? null : textOrNull(root, "message");
                FaqException failure = new FaqException(effectiveCode, response.statusCode(),
                        message != null ? message : abbreviate(raw),
                        isRetryable(effectiveCode, response.statusCode()));
                if (!failure.retryable()) {
                    throw failure;
                }
                last = failure;
            } catch (IOException e) {
                // ConnectException 之类的 getMessage() 常为 null，退化成类名，否则日志里只剩「网络异常：null」
                String detail = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                last = new FaqException(FaqException.CODE_NETWORK, -1, "网络异常：" + detail, true, e);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new FaqException("INTERRUPTED", -1, "请求被中断", false, e);
            }

            if (attempt < maxAttempts) {
                sleepQuietly(backoffMillis * (1L << (attempt - 1)));
            }
        }

        throw last != null ? last : new FaqException("UNKNOWN", -1, "请求失败", false);
    }

    /**
     * 按业务码判断该不该重试，HTTP 状态只看兜底（响应体不是 JSON 时）。
     *
     * <p>两个刻意为之的反直觉判断：</p>
     * <ul>
     *   <li>{@code IDEMPOTENT409}：状态码 409 看着像「冲突，别重试」，但服务端的语义是
     *       「同一个键正在处理，稍后用同一个键再来」——不重试就等于把并发重复提交判死。</li>
     *   <li>{@code TENANT429}：状态码 429 看着像「限流，退避」但它是配额用尽，
     *       重试一百次也不会变，只会多打几十次日志。</li>
     * </ul>
     */
    private static boolean isRetryable(String code, int httpStatus) {
        if (code != null) {
            return switch (code) {
                case "SYS500", "PLUGIN503", "RATE429", "IDEMPOTENT409" -> true;
                default -> false;
            };
        }
        return httpStatus == 429 || httpStatus >= 500;
    }

    /** 签名串固定六段：{@code appId\nmethod\npath\ntimestamp\nnonce\nbody}。 */
    private String sign(String path, String timestamp, String nonce, String body) {
        String content = appId + "\n" + "POST" + "\n" + path + "\n"
                + timestamp + "\n" + nonce + "\n" + body;
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(appSecret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(content.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new FaqException("SIGN_FAILED", -1, "签名计算失败：" + e.getMessage(), false, e);
        }
    }

    // ==================== 工具方法 ====================

    private String writeJson(JsonNode node) {
        try {
            return mapper.writeValueAsString(node);
        } catch (IOException e) {
            throw new FaqException("SERIALIZE_FAILED", -1, "请求体序列化失败：" + e.getMessage(), false, e);
        }
    }

    private JsonNode readJsonOrNull(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return mapper.readTree(raw);
        } catch (IOException e) {
            // 网关 502 时可能返回 HTML，这里不抛，交给上层按 HTTP 状态兜底
            return null;
        }
    }

    private static String textOrNull(JsonNode node, String field) {
        if (node == null) {
            return null;
        }
        JsonNode value = node.get(field);
        return value == null || value.isNull() ? null : value.asText();
    }

    private static String newIdempotencyKey(String prefix) {
        return prefix + "-" + UUID.randomUUID();
    }

    private static String normalizeBaseUrl(String url) {
        String normalized = url.trim();
        while (normalized.endsWith("/")) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        return normalized;
    }

    private static void sleepQuietly(long millis) {
        if (millis <= 0) {
            return;
        }
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static String abbreviate(String text) {
        if (text == null) {
            return "";
        }
        return text.length() <= MAX_DETAIL_LENGTH ? text : text.substring(0, MAX_DETAIL_LENGTH) + "…";
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }

    private static ObjectMapper defaultMapper() {
        return new ObjectMapper()
                // 服务端加字段时客户端不该直接崩
                .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
    }

    // ==================== Builder ====================

    /** {@link FaqClient} 的构造器。参数有 6 个，用构造器重载会难读。 */
    public static final class Builder {

        private String baseUrl;
        private String appId;
        private String appSecret;
        private Duration requestTimeout = Duration.ofSeconds(5);
        private int maxAttempts = 3;
        private long backoffMillis = 200L;
        private ObjectMapper mapper;

        private Builder() {
        }

        /** 服务地址，如 {@code https://faq.example.com}；尾部斜杠会被去掉。 */
        public Builder baseUrl(String baseUrl) {
            this.baseUrl = baseUrl;
            return this;
        }

        /** 接入应用标识，平台端签发凭据时确定。 */
        public Builder appId(String appId) {
            this.appId = appId;
            return this;
        }

        /** 签名密钥。不要打进日志。 */
        public Builder appSecret(String appSecret) {
            this.appSecret = appSecret;
            return this;
        }

        /** 单次请求超时，默认 5 秒。 */
        public Builder requestTimeout(Duration requestTimeout) {
            this.requestTimeout = requestTimeout;
            return this;
        }

        /** 最多尝试次数（含首次），默认 3；传 1 表示不重试。 */
        public Builder maxAttempts(int maxAttempts) {
            this.maxAttempts = maxAttempts;
            return this;
        }

        /** 退避基数，第 n 次重试等待 {@code base * 2^(n-1)} 毫秒，默认 200。 */
        public Builder backoffMillis(long backoffMillis) {
            this.backoffMillis = backoffMillis;
            return this;
        }

        /** 自定义 ObjectMapper（想加模块或改命名策略时用）。 */
        public Builder objectMapper(ObjectMapper mapper) {
            this.mapper = mapper;
            return this;
        }

        public FaqClient build() {
            if (isBlank(baseUrl)) {
                throw new IllegalArgumentException("baseUrl 不能为空");
            }
            if (isBlank(appId)) {
                throw new IllegalArgumentException("appId 不能为空");
            }
            if (isBlank(appSecret)) {
                throw new IllegalArgumentException("appSecret 不能为空");
            }
            if (requestTimeout == null || requestTimeout.isNegative() || requestTimeout.isZero()) {
                throw new IllegalArgumentException("requestTimeout 必须大于 0");
            }
            return new FaqClient(this);
        }
    }
}
