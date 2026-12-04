package com.faqplatform.client;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FaqClientTest {

    private static final String APP_ID = "demo-app";
    private static final String SECRET = "demo-secret-please-change";

    private MockFaqServer server;

    @BeforeEach
    void setUp() throws IOException {
        server = new MockFaqServer();
    }

    @AfterEach
    void tearDown() {
        server.close();
    }

    private FaqClient client() {
        return client(3);
    }

    private FaqClient client(int maxAttempts) {
        return FaqClient.builder()
                .baseUrl(server.baseUrl())
                .appId(APP_ID)
                .appSecret(SECRET)
                .requestTimeout(Duration.ofSeconds(3))
                .maxAttempts(maxAttempts)
                .backoffMillis(5)
                .build();
    }

    private static String okAsk() {
        return """
                {"code":"OK","message":"success","data":{
                  "source":"FAQ","answer":"在登录页点「忘记密码」",
                  "hits":[{"faqId":1,"question":"如何重置密码","score":0.98,"matchedBy":"synonym"},
                          {"faqId":2,"question":"密码忘了","score":0.61,"matchedBy":"fuzzy"}],
                  "traceId":"T-1","costMs":7},"traceId":"T-1"}
                """;
    }

    private static String okFeedback() {
        return "{\"code\":\"OK\",\"message\":\"success\",\"data\":null,\"traceId\":\"T-2\"}";
    }

    private static String error(String code, String message) {
        return "{\"code\":\"" + code + "\",\"message\":\"" + message + "\",\"data\":null,\"traceId\":\"E-1\"}";
    }

    // ==================== 签名与请求形态 ====================

    @Test
    @DisplayName("四个签名头齐全，签名串可被服务端独立复算")
    void sendsVerifiableSignature() throws Exception {
        server.enqueue(200, okAsk());
        try (FaqClient c = client()) {
            c.ask("怎么重置密码");
        }

        MockFaqServer.Recorded req = server.requests().get(0);
        assertEquals("POST", req.method());
        assertEquals(FaqClient.PATH_ASK, req.path());
        assertEquals(APP_ID, req.header("X-App-Id"));
        assertNotNull(req.header("X-Nonce"));
        assertNotNull(req.header("X-Timestamp"));
        assertNotNull(req.header("Idempotency-Key"));
        assertTrue(req.header("Content-Type").startsWith("application/json"));

        String expected = sign("POST", FaqClient.PATH_ASK,
                req.header("X-Timestamp"), req.header("X-Nonce"), req.body());
        assertEquals(expected, req.header("X-Signature"));
    }

    @Test
    @DisplayName("提问结果按 DTO 解析，hits 不为 null")
    void parsesAskResult() {
        server.enqueue(200, okAsk());
        try (FaqClient c = client()) {
            AskResult r = c.ask("怎么重置密码");
            assertEquals("FAQ", r.source());
            assertEquals("在登录页点「忘记密码」", r.answer());
            assertEquals("T-1", r.traceId());
            assertEquals(7L, r.costMs());
            assertEquals(2, r.hits().size());
            assertEquals(1L, r.hits().get(0).faqId());
            assertEquals(0.98, r.hits().get(0).score(), 0.0001);
            assertEquals("synonym", r.hits().get(0).matchedBy());
            assertTrue(r.hitFaq());
            assertFalse(r.fallback());
        }
    }

    @Test
    @DisplayName("未传幂等键时自动生成，与显式传入的都原样透传")
    void idempotencyKeyHandling() {
        server.enqueue(200, okAsk());
        server.enqueue(200, okAsk());
        try (FaqClient c = client()) {
            c.ask("问题一");
            c.ask("问题二", "order-42-turn-3");
        }
        List<MockFaqServer.Recorded> reqs = server.requests();
        assertNotNull(reqs.get(0).header("Idempotency-Key"));
        assertFalse(reqs.get(0).header("Idempotency-Key").isBlank());
        assertEquals("order-42-turn-3", reqs.get(1).header("Idempotency-Key"));
    }

    @Test
    @DisplayName("baseUrl 带尾部斜杠也能用（不会拼出 //openapi）")
    void toleratesTrailingSlash() {
        server.enqueue(200, okAsk());
        try (FaqClient c = FaqClient.builder()
                .baseUrl(server.baseUrl() + "/")
                .appId(APP_ID).appSecret(SECRET)
                .maxAttempts(1).backoffMillis(5).build()) {
            c.ask("x");
        }
        assertEquals(FaqClient.PATH_ASK, server.requests().get(0).path());
    }

    // ==================== 重试策略 ====================

    @Test
    @DisplayName("AUTH401 不重试：签名错了重试只会刷日志")
    void doesNotRetryOnAuthFailure() {
        server.always(401, error("AUTH401", "签名校验失败"));
        try (FaqClient c = client()) {
            FaqException ex = assertThrows(FaqException.class, () -> c.ask("x"));
            assertEquals("AUTH401", ex.code());
            assertEquals(401, ex.httpStatus());
            assertFalse(ex.retryable());
        }
        assertEquals(1, server.requests().size());
    }

    @Test
    @DisplayName("SYS500 重试后成功：共 2 次请求")
    void retriesOnServerErrorThenSucceeds() {
        server.enqueue(500, error("SYS500", "系统异常"));
        server.enqueue(200, okAsk());
        try (FaqClient c = client()) {
            AskResult r = c.ask("x");
            assertEquals("FAQ", r.source());
        }
        assertEquals(2, server.requests().size());
    }

    @Test
    @DisplayName("持续 SYS500 时打满 maxAttempts 次后抛最后一次失败")
    void exhaustsAttempts() {
        server.always(500, error("SYS500", "系统异常"));
        try (FaqClient c = client(3)) {
            FaqException ex = assertThrows(FaqException.class, () -> c.ask("x"));
            assertEquals("SYS500", ex.code());
            assertTrue(ex.retryable());
        }
        assertEquals(3, server.requests().size());
    }

    @Test
    @DisplayName("IDEMPOTENT409 即使 HTTP 200 也要重试：服务端语义是「用同一个键再来」")
    void retriesIdempotentInProgress() {
        // 这一条曾经被我判成「2xx 非 OK 就不重试」，实际会被 retryable() 判成可重试
        server.enqueue(200, error("IDEMPOTENT409", "相同 Idempotency-Key 的请求正在处理中"));
        server.enqueue(200, okAsk());
        try (FaqClient c = client()) {
            AskResult r = c.ask("x");
            assertEquals("FAQ", r.source());
        }
        assertEquals(2, server.requests().size());
    }

    @Test
    @DisplayName("TENANT429 虽是 429 但不重试：配额用尽，重试无解")
    void doesNotRetryOnTenantQuota() {
        server.always(429, error("TENANT429", "租户配额已用尽"));
        try (FaqClient c = client()) {
            FaqException ex = assertThrows(FaqException.class, () -> c.ask("x"));
            assertEquals("TENANT429", ex.code());
            assertFalse(ex.retryable());
        }
        assertEquals(1, server.requests().size());
    }

    @Test
    @DisplayName("重试时 nonce 换新、幂等键与 body 不变、签名随之变化")
    void rotatesNonceButKeepsIdempotencyKey() {
        server.enqueue(500, error("SYS500", "系统异常"));
        server.enqueue(200, okAsk());
        try (FaqClient c = client()) {
            c.ask("怎么重置密码", "fixed-key");
        }

        List<MockFaqServer.Recorded> reqs = server.requests();
        assertEquals(2, reqs.size());
        assertNotEquals(reqs.get(0).header("X-Nonce"), reqs.get(1).header("X-Nonce"));
        assertNotEquals(reqs.get(0).header("X-Signature"), reqs.get(1).header("X-Signature"));
        assertEquals("fixed-key", reqs.get(0).header("Idempotency-Key"));
        assertEquals("fixed-key", reqs.get(1).header("Idempotency-Key"));
        assertEquals(reqs.get(0).body(), reqs.get(1).body());
    }

    @Test
    @DisplayName("网络不通抛 NETWORK，且按可重试处理")
    void wrapsNetworkFailure() {
        FaqClient c = FaqClient.builder()
                .baseUrl(server.baseUrl())
                .appId(APP_ID).appSecret(SECRET)
                .maxAttempts(2).backoffMillis(5)
                .requestTimeout(Duration.ofMillis(500))
                .build();
        server.close();

        FaqException ex = assertThrows(FaqException.class, () -> c.ask("x"));
        assertEquals(FaqException.CODE_NETWORK, ex.code());
        assertEquals(-1, ex.httpStatus());
        assertTrue(ex.retryable());
    }

    // ==================== 反馈 ====================

    @Test
    @DisplayName("反馈体只带非空字段：faqId 为空、备注空白时字段直接省略")
    void feedbackOmitsEmptyFields() {
        server.enqueue(200, okFeedback());
        try (FaqClient c = client()) {
            c.feedback("T-9", null, false, "   ");
        }
        MockFaqServer.Recorded req = server.requests().get(0);
        assertEquals(FaqClient.PATH_FEEDBACK, req.path());
        assertEquals("{\"useful\":false,\"traceId\":\"T-9\"}", req.body());
    }

    @Test
    @DisplayName("反馈体把 faqId 与备注一并带上")
    void feedbackCarriesAllFields() {
        server.enqueue(200, okFeedback());
        try (FaqClient c = client()) {
            c.feedback("T-9", 12L, true, "答案有帮助");
        }
        String body = server.requests().get(0).body();
        assertTrue(body.contains("\"useful\":true"));
        assertTrue(body.contains("\"traceId\":\"T-9\""));
        assertTrue(body.contains("\"faqId\":12"));
        assertTrue(body.contains("\"remark\":\"答案有帮助\""));
    }

    // ==================== 参数校验 ====================

    @Test
    @DisplayName("缺关键配置时在 build 阶段就失败，不要等到第一次请求")
    void builderValidates() {
        assertThrows(IllegalArgumentException.class,
                () -> FaqClient.builder().appId(APP_ID).appSecret(SECRET).build());
        assertThrows(IllegalArgumentException.class,
                () -> FaqClient.builder().baseUrl("http://x").appSecret(SECRET).build());
        assertThrows(IllegalArgumentException.class,
                () -> FaqClient.builder().baseUrl("http://x").appId(APP_ID).build());
        assertThrows(IllegalArgumentException.class,
                () -> FaqClient.builder().baseUrl("http://x").appId(APP_ID).appSecret(SECRET)
                        .requestTimeout(Duration.ZERO).build());
    }

    @Test
    @DisplayName("空问题不发请求，直接参数错误")
    void rejectsBlankQuestion() {
        try (FaqClient c = client()) {
            FaqException ex = assertThrows(FaqException.class, () -> c.ask("  "));
            assertEquals("PARAM400", ex.code());
        }
        assertEquals(0, server.requests().size());
    }

    /** 与服务端一致地独立实现一遍签名，用来验证客户端算得对不对。 */
    private static String sign(String method, String path, String timestamp, String nonce, String body) throws Exception {
        String content = APP_ID + "\n" + method + "\n" + path + "\n" + timestamp + "\n" + nonce + "\n" + body;
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return HexFormat.of().formatHex(mac.doFinal(content.getBytes(StandardCharsets.UTF_8)));
    }
}
