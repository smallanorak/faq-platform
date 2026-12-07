package com.faqplatform.openapi.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.faqplatform.core.context.TenantContext;
import com.faqplatform.core.context.TenantInfo;
import com.faqplatform.openapi.config.OpenApiProperties;
import com.faqplatform.openapi.support.InMemoryNonceStore;
import com.faqplatform.openapi.support.NonceStore;
import com.faqplatform.openapi.support.ResolvedAppCredential;
import com.faqplatform.openapi.support.SignatureVerifier;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

/**
 * 签名过滤器测试：合法签名放行并写入租户上下文，非法签名拒绝，nonce 重放拒绝，
 * 签名与 method/path 绑定。
 */
class OpenApiSignatureFilterTest {

    private static final String APP_ID = "demo-app";
    private static final String SECRET = "demo-secret";
    private static final String BODY = "{\"question\":\"你好\"}";
    private static final String METHOD = "POST";
    private static final String PATH = "/openapi/v1/qa/ask";

    private final NonceStore nonceStore = new InMemoryNonceStore();
    private final OpenApiProperties properties = new OpenApiProperties(
            List.of(new OpenApiProperties.AppCredential(APP_ID, SECRET, 1L, 0, "OFF", List.of())),
            300,
            Duration.ofMinutes(5),
            20,
            "memory",
            "X-App-Id",
            "X-Timestamp",
            "X-Nonce",
            "X-Signature",
            List.of());
    private final OpenApiSignatureFilter filter = new OpenApiSignatureFilter(
            properties,
            appId -> properties.find(appId).map(ResolvedAppCredential::fromConfig),
            nonceStore,
            null,
            new ObjectMapper());

    @AfterEach
    void clearContext() {
        TenantContext.clear();
    }

    @Test
    void validSignaturePassesAndSetsTenant() throws Exception {
        String timestamp = String.valueOf(System.currentTimeMillis());
        MockHttpServletRequest request = request(
                timestamp, "nonce-1", SignatureVerifier.sign(SECRET, APP_ID, METHOD, PATH, timestamp, "nonce-1", BODY));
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
        filter.doFilter(
                request(String.valueOf(System.currentTimeMillis()), "nonce-2", "deadbeef"), response, (req, res) -> {});

        assertEquals(401, response.getStatus());
        assertTrue(response.getContentAsString(StandardCharsets.UTF_8).contains("AUTH401"));
    }

    @Test
    void expiredTimestampRejected() throws Exception {
        String timestamp = String.valueOf(System.currentTimeMillis() - 3600_000L);
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(
                request(
                        timestamp,
                        "nonce-3",
                        SignatureVerifier.sign(SECRET, APP_ID, METHOD, PATH, timestamp, "nonce-3", BODY)),
                response,
                (req, res) -> {});

        assertEquals(401, response.getStatus());
        assertTrue(response.getContentAsString(StandardCharsets.UTF_8).contains("AUTH402"));
    }

    @Test
    void nonceReplayRejected() throws Exception {
        String timestamp = String.valueOf(System.currentTimeMillis());
        String signature = SignatureVerifier.sign(SECRET, APP_ID, METHOD, PATH, timestamp, "nonce-4", BODY);
        filter.doFilter(request(timestamp, "nonce-4", signature), new MockHttpServletResponse(), (req, res) -> {});

        MockHttpServletResponse second = new MockHttpServletResponse();
        filter.doFilter(request(timestamp, "nonce-4", signature), second, (req, res) -> {});
        assertEquals(401, second.getStatus());
        assertTrue(second.getContentAsString(StandardCharsets.UTF_8).contains("AUTH403"));
    }

    @Test
    void secondPrecisionTimestampAccepted() throws Exception {
        String timestamp = String.valueOf(System.currentTimeMillis() / 1000);
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicReference<TenantInfo> captured = new AtomicReference<>();

        filter.doFilter(
                request(
                        timestamp,
                        "nonce-sec",
                        SignatureVerifier.sign(SECRET, APP_ID, METHOD, PATH, timestamp, "nonce-sec", BODY)),
                response,
                (req, res) -> captured.set(TenantContext.get()));

        assertEquals(200, response.getStatus(), "10 位秒级时间戳必须被接受，接入方按行业惯例传秒");
        assertNotNull(captured.get());
    }

    @Test
    void expiredSecondPrecisionTimestampRejected() throws Exception {
        String timestamp = String.valueOf(System.currentTimeMillis() / 1000 - 3600);
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(
                request(
                        timestamp,
                        "nonce-sec-old",
                        SignatureVerifier.sign(SECRET, APP_ID, METHOD, PATH, timestamp, "nonce-sec-old", BODY)),
                response,
                (req, res) -> {});

        assertEquals(401, response.getStatus());
        assertTrue(response.getContentAsString(StandardCharsets.UTF_8).contains("AUTH402"), "秒级超窗必须同样被拒绝，不能因为换算放过旧请求");
    }

    @Test
    void signatureForAnotherPathIsRejected() throws Exception {
        String timestamp = String.valueOf(System.currentTimeMillis());
        String signature =
                SignatureVerifier.sign(SECRET, APP_ID, METHOD, "/openapi/v1/other", timestamp, "nonce-path", BODY);
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request(timestamp, "nonce-path", signature), response, (req, res) -> {});

        assertEquals(401, response.getStatus(), "为其它路径签发的签名不能在本端点使用");
        assertTrue(response.getContentAsString(StandardCharsets.UTF_8).contains("AUTH401"));
    }

    @Test
    void signatureForAnotherMethodIsRejected() throws Exception {
        String timestamp = String.valueOf(System.currentTimeMillis());
        String signature = SignatureVerifier.sign(SECRET, APP_ID, "GET", PATH, timestamp, "nonce-method", BODY);
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request(timestamp, "nonce-method", signature), response, (req, res) -> {});

        assertEquals(401, response.getStatus(), "为其它方法签发的签名不能用于当前请求");
        assertTrue(response.getContentAsString(StandardCharsets.UTF_8).contains("AUTH401"));
    }

    @Test
    void queryStringIsNotPartOfSignature() throws Exception {
        String timestamp = String.valueOf(System.currentTimeMillis());
        String signature = SignatureVerifier.sign(SECRET, APP_ID, METHOD, PATH, timestamp, "nonce-query", BODY);
        MockHttpServletRequest request = request(timestamp, "nonce-query", signature);
        request.setQueryString("page=1");
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request, response, (req, res) -> {});

        assertEquals(200, response.getStatus(), "签名只覆盖路径，查询串不参与");
    }

    @Test
    void timestampUnitConversion() {
        long seconds = 1_760_000_000L;
        assertEquals(seconds * 1000L, OpenApiSignatureFilter.toEpochMillis(seconds));
        long millis = 1_760_000_000_123L;
        assertEquals(millis, OpenApiSignatureFilter.toEpochMillis(millis));
    }

    private MockHttpServletRequest request(String timestamp, String nonce, String signature) {
        MockHttpServletRequest request = new MockHttpServletRequest(METHOD, PATH);
        request.setContent(BODY.getBytes(StandardCharsets.UTF_8));
        request.addHeader("X-App-Id", APP_ID);
        request.addHeader("X-Timestamp", timestamp);
        request.addHeader("X-Nonce", nonce);
        request.addHeader("X-Signature", signature);
        return request;
    }
}
