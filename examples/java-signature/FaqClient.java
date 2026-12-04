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
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * FAQ Platform 开放接口客户端（零依赖，只用 JDK 自带的 HttpClient 与 javax.crypto）。
 *
 * <p>这不是「演示脚本」，而是一个可以放进项目里用的最小客户端：连接复用、超时、
 * 指数退避重试、幂等键、错误码封装都有了。要再往上做 SDK，还差的只是发布流程与
 * 更完整的 DTO。</p>
 *
 * <h3>三个容易做错的地方</h3>
 * <ol>
 *   <li><b>重试时要换 nonce、但不能换 Idempotency-Key。</b>nonce 换了才不会撞
 *       {@code AUTH_NONCE_REPLAY}；Idempotency-Key 保持不变，服务端才会把重复请求
 *       识别成同一个操作，而不是重复记一次调用。</li>
 *   <li><b>body 只序列化一次。</b>签名和发送必须用同一个字符串，任何「先签名再让
 *       JSON 库重新格式化」的做法都会验签失败。</li>
 *   <li><b>只重试值得重试的。</b>429 与 5xx 重试；4xx（除 429）与业务码失败重试
 *       没有意义，重试只会放大问题。</li>
 * </ol>
 */
public final class FaqClient implements AutoCloseable {

    /** 提问端点。 */
    public static final String ASK = "/openapi/v1/qa/ask";
    /** 反馈端点。 */
    public static final String FEEDBACK = "/openapi/v1/qa/feedback";

    private final String baseUrl;
    private final String appId;
    private final String appSecret;
    private final HttpClient http;
    private final Duration requestTimeout;
    private final int maxAttempts;
    private final long baseBackoffMillis;

    public FaqClient(String baseUrl, String appId, String appSecret) {
        this(baseUrl, appId, appSecret, Duration.ofSeconds(5), 3, 200L);
    }

    /**
     * @param baseUrl            服务地址，如 {@code http://localhost:8080}
     * @param appId              接入应用标识
     * @param appSecret          签名密钥（不要打进日志）
     * @param requestTimeout     单次请求超时（含连接）
     * @param maxAttempts        最多尝试次数，含首次；1 表示不重试
     * @param baseBackoffMillis  退避基数，第 n 次重试等待 base * 2^(n-1)
     */
    public FaqClient(String baseUrl, String appId, String appSecret,
                     Duration requestTimeout, int maxAttempts, long baseBackoffMillis) {
        this.baseUrl = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        this.appId = appId;
        this.appSecret = appSecret;
        this.requestTimeout = requestTimeout;
        this.maxAttempts = Math.max(1, maxAttempts);
        this.baseBackoffMillis = Math.max(0, baseBackoffMillis);
        // HttpClient 自己维护连接池，整个客户端生命周期复用一个实例即可；
        // 每次请求新建 HttpClient 是新手最常犯的写法，会把连接复用全部抵消掉。
        this.http = HttpClient.newBuilder()
                .connectTimeout(requestTimeout)
                .version(HttpClient.Version.HTTP_1_1)
                .build();
    }

    /** 提问（自动生成幂等键，适合一次性调用）。 */
    public AskResult ask(String question) {
        return ask(question, null);
    }

    /**
     * 提问。
     *
     * @param idempotencyKey 幂等键，1–64 位字母/数字/点/下划线/冒号/短横线；null 表示自动生成。
     *                       同一个 key 在服务端的幂等窗口内只会产生一次调用记录
     */
    public AskResult ask(String question, String idempotencyKey) {
        String key = idempotencyKey == null || idempotencyKey.isBlank()
                ? "ask-" + UUID.randomUUID() : idempotencyKey;
        String body = "{\"question\":\"" + jsonEscape(question) + "\"}";
        String json = execute(ASK, body, key);
        return new AskResult(jsonString(json, "source"), jsonString(json, "answer"),
                jsonString(json, "traceId"), jsonNumber(json, "costMs"), json);
    }

    /** 提交反馈（自动生成幂等键）。 */
    public void feedback(String traceId, Long faqId, boolean useful, String remark) {
        feedback(traceId, faqId, useful, remark, null);
    }

    /** 提交反馈。traceId 为 null 时服务端无法把反馈关联到具体问答，只记一条孤立反馈。 */
    public void feedback(String traceId, Long faqId, boolean useful, String remark, String idempotencyKey) {
        String key = idempotencyKey == null || idempotencyKey.isBlank()
                ? "fb-" + UUID.randomUUID() : idempotencyKey;
        StringBuilder sb = new StringBuilder("{\"useful\":").append(useful);
        if (traceId != null && !traceId.isBlank()) {
            sb.append(",\"traceId\":\"").append(jsonEscape(traceId)).append('"');
        }
        if (faqId != null && faqId > 0) {
            sb.append(",\"faqId\":").append(faqId);
        }
        if (remark != null && !remark.isBlank()) {
            sb.append(",\"remark\":\"").append(jsonEscape(remark)).append('"');
        }
        sb.append('}');
        execute(FEEDBACK, sb.toString(), key);
    }

    @Override
    public void close() {
        // HttpClient 没有显式关闭接口（JDK 21 起有 close），这里保留 AutoCloseable 只为调用方习惯
    }

    // ==================== 内部实现 ====================

    private String execute(String path, String body, String idempotencyKey) {
        FaqException last = null;
        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            // nonce 每次重试都要换：它是防重放的一次性凭证，复用会被判 AUTH_NONCE_REPLAY
            String timestamp = String.valueOf(System.currentTimeMillis());
            String nonce = UUID.randomUUID().toString().replace("-", "");
            String signature = sign(path, timestamp, nonce, body);

            HttpRequest.Builder builder = HttpRequest.newBuilder()
                    .uri(URI.create(baseUrl + path))
                    .timeout(requestTimeout)
                    .header("Content-Type", "application/json; charset=utf-8")
                    .header("X-App-Id", appId)
                    .header("X-Timestamp", timestamp)
                    .header("X-Nonce", nonce)
                    .header("X-Signature", signature)
                    // 幂等键跨重试保持不变，服务端据此识别「这是同一个操作」
                    .header("Idempotency-Key", idempotencyKey)
                    .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));

            try {
                HttpResponse<String> resp = http.send(builder.build(),
                        HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
                String respBody = resp.body() == null ? "" : resp.body();
                String respCode = jsonString(respBody, "code");

                if (resp.statusCode() / 100 == 2 && "OK".equals(respCode)) {
                    return respBody;
                }

                String code = respCode == null ? "HTTP_" + resp.statusCode() : respCode;
                String message = jsonString(respBody, "message");
                FaqException ex = new FaqException(code, resp.statusCode(),
                        message == null ? abbreviate(respBody) : message,
                        retryable(code, resp.statusCode()));
                if (!ex.retryable()) {
                    throw ex;
                }
                last = ex;
            } catch (IOException ex) {
                // ConnectException 等常见异常 getMessage() 为 null，退化成类名，否则日志里只剩「null」
                String detail = ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage();
                last = new FaqException("NETWORK", -1, "网络异常：" + detail, true, ex);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new FaqException("INTERRUPTED", -1, "请求被中断", false, ex);
            }

            if (attempt < maxAttempts) {
                sleepQuietly(baseBackoffMillis * (1L << (attempt - 1)));
            }
        }
        throw last == null ? new FaqException("UNKNOWN", -1, "请求失败", false) : last;
    }

    /** 签名串固定六段：appId \n method \n path \n timestamp \n nonce \n body。 */
    private String sign(String path, String timestamp, String nonce, String body) {
        String content = appId + "\n" + "POST" + "\n" + path + "\n"
                + timestamp + "\n" + nonce + "\n" + body;
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(appSecret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(content.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception ex) {
            throw new FaqException("SIGN_FAILED", -1, "签名计算失败：" + ex.getMessage(), false, ex);
        }
    }

    /**
     * 按业务码判断该不该重试，HTTP 状态只做兜底。
     *
     * <p>两个刻意不重试的例子：{@code TENANT429} 虽然是 429，但它表示「配额已用尽」，
     * 重试一百次也不会变；{@code AUTH401/402/403} 是签名或时间问题，重试只会刷日志。
     * 反过来 {@code IDEMPOTENT409} 是服务端在说「同一个键正在处理，稍后用同一个键再来」，
     * 这种情况必须重试，否则并发重复提交会直接失败。</p>
     */
    private static boolean retryable(String code, int status) {
        if (code != null) {
            return switch (code) {
                case "SYS500", "PLUGIN503", "RATE429", "IDEMPOTENT409" -> true;
                default -> false;
            };
        }
        return status == 429 || status >= 500;
    }

    private static void sleepQuietly(long millis) {
        if (millis <= 0) {
            return;
        }
        try {
            Thread.sleep(millis);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }

    private static String abbreviate(String s) {
        if (s == null) {
            return "";
        }
        return s.length() <= 200 ? s : s.substring(0, 200) + "…";
    }

    static String jsonEscape(String s) {
        StringBuilder sb = new StringBuilder(s.length() + 8);
        for (char c : s.toCharArray()) {
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> sb.append(c);
            }
        }
        return sb.toString();
    }

    /** 只取本项目响应里的扁平字段；生产建议换成 Jackson 绑定到具体 DTO。 */
    static String jsonString(String json, String field) {
        if (json == null) {
            return null;
        }
        Matcher m = Pattern.compile("\"" + Pattern.quote(field) + "\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"")
                .matcher(json);
        return m.find() ? unescape(m.group(1)) : null;
    }

    static long jsonNumber(String json, String field) {
        if (json == null) {
            return 0L;
        }
        Matcher m = Pattern.compile("\"" + Pattern.quote(field) + "\"\\s*:\\s*(\\d+)").matcher(json);
        return m.find() ? Long.parseLong(m.group(1)) : 0L;
    }

    private static String unescape(String s) {
        return s.replace("\\\"", "\"").replace("\\\\", "\\")
                .replace("\\n", "\n").replace("\\r", "\r").replace("\\t", "\t");
    }

    /**
     * 一次提问的结果。
     *
     * @param source  FAQ=命中已有 FAQ / GENERATED=大模型生成 / FALLBACK=兜底 / REJECTED=被内容策略拦截
     * @param answer  要展示给用户的文本
     * @param traceId 本次请求的追踪号；提交反馈时必须带上它
     * @param rawJson 原始响应，便于排查或取 {@code hits}
     */
    public record AskResult(String source, String answer, String traceId, long costMs, String rawJson) {

        /** 是否直接命中了 FAQ（而不是兜底或生成）。 */
        public boolean hitFaq() {
            return "FAQ".equals(source);
        }
    }

    /** 服务端返回的错误，或客户端侧的传输错误。 */
    public static class FaqException extends RuntimeException {

        private static final long serialVersionUID = 1L;

        private final String code;
        private final int httpStatus;
        private final boolean retryable;

        public FaqException(String code, int httpStatus, String message, boolean retryable) {
            this(code, httpStatus, message, retryable, null);
        }

        public FaqException(String code, int httpStatus, String message, boolean retryable, Throwable cause) {
            super(message, cause);
            this.code = code;
            this.httpStatus = httpStatus;
            this.retryable = retryable;
        }

        /** 服务端错误码，如 {@code AUTH_SIGN_INVALID}；传输错误为 {@code NETWORK}。 */
        public String code() {
            return code;
        }

        public int httpStatus() {
            return httpStatus;
        }

        /** 该错误是否值得重试（客户端已按此判断过，保留给调用方做自定义策略）。 */
        public boolean retryable() {
            return retryable;
        }
    }
}
