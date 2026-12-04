/**
 * FAQ Platform 接入示例：签名 → 提问 → 反馈 → 幂等复放。
 *
 * <p>业务逻辑都在 {@link FaqClient} 里，这个类只负责把调用串起来并打印结果。
 * 零依赖，JDK 17 可以直接运行（会自动编译同目录的 FaqClient.java）：</p>
 *
 * <pre>
 * java Example.java "怎么重置密码"
 * </pre>
 *
 * <p>环境变量：{@code FAQ_BASE_URL} / {@code FAQ_APP_ID} / {@code FAQ_APP_SECRET}，
 * 默认指向本地的演示凭据。</p>
 */
public class Example {

    public static void main(String[] args) {
        String baseUrl = env("FAQ_BASE_URL", "http://localhost:8080");
        String appId = env("FAQ_APP_ID", "demo-app");
        String appSecret = env("FAQ_APP_SECRET", "demo-secret-please-change");
        String question = args.length > 0 ? String.join(" ", args) : "怎么重置密码";

        // try-with-resources：客户端内部持有一个 HttpClient 连接池，用完关掉
        try (FaqClient client = new FaqClient(baseUrl, appId, appSecret)) {

            // ---------- 1. 提问 ----------
            FaqClient.AskResult result = client.ask(question);
            System.out.println("问     : " + question);
            System.out.println("来源   : " + result.source()
                    + "   (FAQ=命中 / GENERATED=生成 / FALLBACK=兜底 / REJECTED=拦截)");
            System.out.println("答案   : " + result.answer());
            System.out.println("耗时   : " + result.costMs() + " ms");
            System.out.println("traceId: " + result.traceId());

            // ---------- 2. 反馈 ----------
            // traceId 是反馈的抓手：没有它，负反馈无法回指到具体那次问答
            boolean useful = !question.contains("差评");
            client.feedback(result.traceId(), null, useful,
                    useful ? "示例：答案有帮助" : "示例：答非所问");
            System.out.println("反馈   : 已提交（useful=" + useful + "）");

            // ---------- 3. 幂等：同一个 key 重复提交 ----------
            // 客户端重试时靠的就是这个机制：网络超时重发不会变成两次调用记录
            String idempotencyKey = "example-" + Math.abs(question.hashCode());
            FaqClient.AskResult first = client.ask(question, idempotencyKey);
            FaqClient.AskResult second = client.ask(question, idempotencyKey);
            boolean sameTrace = first.traceId() != null && first.traceId().equals(second.traceId());
            System.out.println("幂等   : key=" + idempotencyKey + " → "
                    + (sameTrace ? "两次返回同一 traceId，重复请求被服务端吸收" : "两次 traceId 不同（幂等未生效）"));

            if (!result.hitFaq()) {
                System.out.println();
                System.out.println("提示：来源不是 FAQ，说明这个问题没被召回。到管理台「未命中待办」里可以把它转成草稿。");
            }
        } catch (FaqClient.FaqException ex) {
            System.err.println("调用失败 [" + ex.code() + "] HTTP " + ex.httpStatus() + "：" + ex.getMessage());
            System.err.println("排查见 README 的「常见错误」表。");
            System.exit(1);
        }
    }

    private static String env(String key, String fallback) {
        String v = System.getenv(key);
        return v == null || v.isBlank() ? fallback : v.trim();
    }
}
