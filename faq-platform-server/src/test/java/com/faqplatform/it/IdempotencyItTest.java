package com.faqplatform.it;

import com.faqplatform.openapi.support.SignatureVerifier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

import java.time.Instant;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 链路二：开放接口幂等。
 *
 * <p>走真实签名过滤器与真实请求链路，验证"同键只写一次"和"ask / feedback 键空间互不占位"——
 * 这两条都是只测 Controller 单测容易漏掉过滤器行为的地方。</p>
 */
@EnabledIf("com.faqplatform.it.ItDatabase#available")
class IdempotencyItTest extends MySqlItBase {

    private static final String ASK_PATH = "/openapi/v1/qa/ask";
    private static final String FEEDBACK_PATH = "/openapi/v1/qa/feedback";

    @Test
    void repeatedFeedbackWithSameKeyIsWrittenOnce() {
        String key = "it-feedback-" + UUID.randomUUID();
        String traceId = "it-trace-" + UUID.randomUUID();

        ResponseEntity<String> first = post(FEEDBACK_PATH,
                "{\"traceId\":\"" + traceId + "\",\"useful\":false,\"remark\":\"首次提交\"}", key);
        assertEquals(200, first.getStatusCode().value(), first.getBody());
        assertEquals("false", first.getHeaders().getFirst("Idempotent-Replay"));

        ResponseEntity<String> replay = post(FEEDBACK_PATH,
                "{\"traceId\":\"" + traceId + "\",\"useful\":false,\"remark\":\"重复提交\"}", key);
        assertEquals(200, replay.getStatusCode().value(), replay.getBody());
        assertEquals("true", replay.getHeaders().getFirst("Idempotent-Replay"));

        Integer rows = jdbc.queryForObject(
                "SELECT COUNT(1) FROM faq_feedback WHERE tenant_id = ? AND trace_id = ?",
                Integer.class, TENANT_A, traceId);
        assertEquals(1, rows, "同键重复提交只能落一条反馈");
    }

    @Test
    void sameKeyOnAskAndFeedbackDoesNotCollide() {
        String key = "it-shared-" + UUID.randomUUID();

        ResponseEntity<String> ask = post(ASK_PATH, "{\"question\":\"如何申请账号\"}", key);
        assertEquals(200, ask.getStatusCode().value(), ask.getBody());
        assertEquals("false", ask.getHeaders().getFirst("Idempotent-Replay"));

        ResponseEntity<String> feedback = post(FEEDBACK_PATH,
                "{\"traceId\":\"it-trace-shared\",\"useful\":true}", key);
        assertEquals(200, feedback.getStatusCode().value(),
                "同一串键在 ask 与 feedback 之间应互不占位，实际：" + feedback.getBody());
        assertEquals("false", feedback.getHeaders().getFirst("Idempotent-Replay"));
    }

    private ResponseEntity<String> post(String path, String body, String idempotencyKey) {
        String nonce = UUID.randomUUID().toString().replace("-", "");
        long timestamp = Instant.now().getEpochSecond();
        String signature = SignatureVerifier.sign(APP_SECRET, APP_ID, "POST", path,
                String.valueOf(timestamp), nonce, body);

        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set("X-App-Id", APP_ID);
        headers.set("X-Timestamp", String.valueOf(timestamp));
        headers.set("X-Nonce", nonce);
        headers.set("X-Signature", signature);
        headers.set("Idempotency-Key", idempotencyKey);
        return http.exchange(baseUrl() + path, HttpMethod.POST, new HttpEntity<>(body, headers), String.class);
    }
}
