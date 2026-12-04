import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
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
 * FAQ Platform 开放接口最小接入示例：签名 → 提问 → 反馈。
 *
 * <p>零依赖，只用 JDK 自带的 HttpClient 与 javax.crypto。JDK 17 可直接单文件运行：</p>
 * <pre>
 * java Example.java "怎么重置密码"
 * </pre>
 *
 * <p>签名串固定六段，顺序不能错：</p>
 * <pre>
 * appId \n method \n path \n timestamp \n nonce \n body
 * </pre>
 *
 * <p>几个容易踩的点，注释里都有对应位置：path 不含查询串、body 必须是实际发送的原始字符串、
 * nonce 每次必须不同、HMAC 输出小写十六进制。</p>
 */
public class Example {

    private static final String ASK_PATH = "/openapi/v1/qa/ask";
    private static final String FEEDBACK_PATH = "/openapi/v1/qa/feedback";

    public static void main(String[] args) throws Exception {
        String baseUrl = env("FAQ_BASE_URL", "http://localhost:8080");
        String appId = env("FAQ_APP_ID", "demo-app");
        String appSecret = env("FAQ_APP_SECRET", "demo-secret-please-change");
        String question = args.length > 0 ? String.join(" ", args) : "怎么重置密码";

        HttpClient http = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .build();

        // ---------- 1. 提问 ----------
        String askBody = "{\"question\":\"" + escapeJson(question) + "\"}";
        HttpResponse<String> askResp = post(http, baseUrl, appId, appSecret, ASK_PATH, askBody);
        requireOk("ask", askResp);

        String source = extract(askResp.body(), "\"source\"\\s*:\\s*\"([^\"]*)\"");
        String answer = extract(askResp.body(), "\"answer\"\\s*:\\s*\"([^\"]*)\"");
        String traceId = extract(askResp.body(), "\"traceId\"\\s*:\\s*\"([^\"]*)\"");

        System.out.println("问     : " + question);
        System.out.println("来源   : " + source + "   (FAQ=命中 / GENERATED=生成 / FALLBACK=兜底 / REJECTED=拦截)");
        System.out.println("答案   : " + answer);
        System.out.println("traceId: " + traceId);

        // ---------- 2. 反馈 ----------
        // traceId 是反馈的唯一抓手：没有它，负反馈无法回指到具体那次问答
        boolean useful = !question.contains("差评");
        String feedbackBody = "{\"traceId\":\"" + traceId + "\","
                + "\"useful\":" + useful + ","
                + "\"remark\":\"" + (useful ? "示例：答案有帮助" : "示例：答非所问") + "\"}";
        HttpResponse<String> fbResp = post(http, baseUrl, appId, appSecret, FEEDBACK_PATH, feedbackBody);
        requireOk("feedback", fbResp);
        System.out.println("反馈   : 已提交（useful=" + useful + "），负反馈会出现在管理台「未命中待办」");
    }

    /**
     * 发一个签过名的 POST。
     *
     * <p>时间戳给毫秒即可，服务端兼容 10 位（秒）与 13 位（毫秒）；容差默认 300 秒，
     * 所以机器时钟一定要对时（NTP），否则会拿到 AUTH_TIMESTAMP_EXPIRED。</p>
     */
    private static HttpResponse<String> post(HttpClient http, String baseUrl, String appId,
                                             String appSecret, String path, String body) throws Exception {
        String timestamp = String.valueOf(System.currentTimeMillis());
        String nonce = UUID.randomUUID().toString().replace("-", "");
        String signature = sign(appSecret, appId, "POST", path, timestamp, nonce, body);

        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(baseUrl + path))
                .timeout(Duration.ofSeconds(10))
                .header("Content-Type", "application/json; charset=utf-8")
                .header("X-App-Id", appId)
                .header("X-Timestamp", timestamp)
                .header("X-Nonce", nonce)
                .header("X-Signature", signature)
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                .build();
        return http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    /**
     * 计算签名：HMAC-SHA256，输出小写十六进制。
     *
     * <p><b>path 必须与发送的完全一致</b>：不含查询串，不做尾部斜杠归一化。
     * <b>body 必须与发送的字节完全一致</b>：先签名再改 JSON（哪怕只是调整字段顺序或空格）
     * 都会验签失败——生产环境请对同一个字符串既签名又发送。</p>
     */
    static String sign(String secret, String appId, String method, String path,
                       String timestamp, String nonce, String body) throws Exception {
        String content = appId + "\n" + method + "\n" + path + "\n"
                + timestamp + "\n" + nonce + "\n" + (body == null ? "" : body);
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return HexFormat.of().formatHex(mac.doFinal(content.getBytes(StandardCharsets.UTF_8)));
    }

    private static void requireOk(String step, HttpResponse<String> resp) {
        String body = resp.body() == null ? "" : resp.body();
        if (resp.statusCode() / 100 != 2 || !body.contains("\"code\":\"OK\"")) {
            throw new IllegalStateException(step + " 失败：HTTP " + resp.statusCode() + " -> " + body);
        }
    }

    /** 示例用正则取值，够用但不处理转义引号；生产请用 Jackson 绑定到 AnswerResult。 */
    private static String extract(String json, String regex) {
        Matcher m = Pattern.compile(regex).matcher(json);
        return m.find() ? m.group(1) : "";
    }

    private static String escapeJson(String s) {
        return s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n");
    }

    private static String env(String key, String fallback) {
        String v = System.getenv(key);
        return v == null || v.isBlank() ? fallback : v.trim();
    }
}
