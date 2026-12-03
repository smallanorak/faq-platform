package com.faqplatform.openapi.web;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.faqplatform.core.context.TenantContext;
import com.faqplatform.core.context.TenantInfo;
import com.faqplatform.openapi.config.OpenApiProperties;
import com.faqplatform.openapi.support.InMemoryNonceStore;
import com.faqplatform.openapi.support.NonceStore;
import com.faqplatform.openapi.support.SignatureVerifier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * 签名过滤器测试：合法签名放行并写入租户上下文，非法签名拒绝，nonce 重放拒绝。
 */
class OpenApiSignatureFilterTest {

    private static final String APP_ID = "demo-app";
    private static final String SECRET = "demo-secret";
    private static final String BODY = "{\"question\":\"你好\"}";

    private final NonceStore nonceStore = new InMemoryNonceStore();
    private final OpenApiSignatureFilter filter = new OpenApiSignatureFilter(
            new OpenApiProperties(List.of(new OpenApiProperties.AppCredential(APP_ID, SECRET, 1L)),
                    300, Duration.ofMinutes(5), 20, "memory",
                    "X-App-Id", "X-Timestamp", "X-Nonce", "X-Signature"),
            nonceStore, null, new ObjectMapper());

    @AfterEach
    void clearContext() {
        TenantContext.clear();
    }

    @Test
    void validSignaturePassesAndSetsTenant() throws Exception {
        String timestamp = String.valueOf(System.currentTimeMillis());
        String nonce = "nonce-1";
        MockHttpServletRequest request = request(timestamp, nonce,
                SignatureVerifier.sign(SECRET, APP_ID, timestamp, nonce, BODY));
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicReference<TenantInfo> captured = new AtomicReference<>();

        filter.doFilter(request, response, (req, res) -> captured.set(TenantContext.get()));

        assertEquals(200, response.getStatus());
        assertNotNull(captured.get());
        assertEquals(1L, captured.get().tenantId());
        assertNull(TenantContext.get(), "过滤器结束必须清理租户上下文");
    }

    @Test
    void invalidSignatureRejected() throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(request(String.valueOf(System.currentTimeMillis()), "nonce-2", "deadbeef"),
                response, (req, res) -> {
                });

        assertEquals(401, response.getStatus());
        assertEquals(true, response.getContentAsString(StandardCharsets.UTF_8).contains("AUTH401"));
    }

    @Test
    void expiredTimestampRejected() throws Exception {
        String timestamp = String.valueOf(System.currentTimeMillis() - 3600_000L);
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(request(timestamp, "nonce-3",
                        SignatureVerifier.sign(SECRET, APP_ID, timestamp, "nonce-3", BODY)),
                response, (req, res) -> {
                });

        assertEquals(401, response.getStatus());
        assertEquals(true, response.getContentAsString(StandardCharsets.UTF_8).contains("AUTH402"));
    }

    @Test
    void nonceReplayRejected() throws Exception {
        String timestamp = String.valueOf(System.currentTimeMillis());
        String signature = SignatureVerifier.sign(SECRET, APP_ID, timestamp, "nonce-4", BODY);
        filter.doFilter(request(timestamp, "nonce-4", signature), new MockHttpServletResponse(),
                (req, res) -> {
                });

        MockHttpServletResponse second = new MockHttpServletResponse();
        filter.doFilter(request(timestamp, "nonce-4", signature), second, (req, res) -> {
        });
        assertEquals(401, second.getStatus());
        assertEquals(true, second.getContentAsString(StandardCharsets.UTF_8).contains("AUTH403"));
    }

    private MockHttpServletRequest request(String timestamp, String nonce, String signature) {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/openapi/v1/qa/ask");
        request.setContent(BODY.getBytes(StandardCharsets.UTF_8));
        request.addHeader("X-App-Id", APP_ID);
        request.addHeader("X-Timestamp", timestamp);
        request.addHeader("X-Nonce", nonce);
        request.addHeader("X-Signature", signature);
        return request;
    }
}
