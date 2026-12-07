package com.faqplatform.openapi.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.faqplatform.core.context.TenantContext;
import com.faqplatform.core.context.TenantInfo;
import com.faqplatform.core.net.IpPolicy;
import com.faqplatform.openapi.config.OpenApiProperties;
import com.faqplatform.openapi.support.InMemoryTenantRateLimiter;
import com.faqplatform.openapi.support.ResolvedAppCredential;
import com.faqplatform.openapi.support.TenantRateLimiter;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

/**
 * 限流过滤器：超出最大 QPS 时返回 429，未超出时放行。
 */
class RateLimitFilterTest {

    private final TenantRateLimiter limiter = new InMemoryTenantRateLimiter();
    private final RateLimitFilter filter = new RateLimitFilter(
            new OpenApiProperties(
                    List.of(),
                    300,
                    Duration.ofMinutes(5),
                    2,
                    "memory",
                    "X-App-Id",
                    "X-Timestamp",
                    "X-Nonce",
                    "X-Signature",
                    List.of()),
            limiter,
            null,
            new ObjectMapper());

    @AfterEach
    void clearContext() {
        TenantContext.clear();
    }

    @Test
    void rejectsWhenQpsExceeded() throws Exception {
        TenantContext.set(new TenantInfo(1L, "demo-app", "trace-1", "zh-CN"));
        AtomicInteger passed = new AtomicInteger();

        for (int i = 0; i < 2; i++) {
            MockHttpServletResponse response = new MockHttpServletResponse();
            filter.doFilter(request(), response, (req, res) -> passed.incrementAndGet());
            assertEquals(200, response.getStatus());
        }

        MockHttpServletResponse rejected = new MockHttpServletResponse();
        filter.doFilter(request(), rejected, (req, res) -> passed.incrementAndGet());

        assertEquals(2, passed.get(), "超出配额的请求不应进入业务链路");
        assertEquals(429, rejected.getStatus());
        assertTrue(rejected.getContentAsString(StandardCharsets.UTF_8).contains("RATE429"));
        assertEquals("1", rejected.getHeader("Retry-After"));
    }

    @Test
    void skipsWhenTenantContextMissing() throws Exception {
        AtomicInteger passed = new AtomicInteger();
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(request(), response, (req, res) -> passed.incrementAndGet());

        assertEquals(1, passed.get());
        assertEquals(200, response.getStatus());
    }

    @Test
    void appLevelQpsOverridesTenantDefault() throws Exception {
        // 默认配额 100，应用级 1：应用级优先，第二个请求就该被拒
        RateLimitFilter appFilter = new RateLimitFilter(
                new OpenApiProperties(
                        List.of(),
                        300,
                        Duration.ofMinutes(5),
                        100,
                        "memory",
                        "X-App-Id",
                        "X-Timestamp",
                        "X-Nonce",
                        "X-Signature",
                        List.of()),
                new InMemoryTenantRateLimiter(),
                null,
                new ObjectMapper(),
                appId -> Optional.of(new ResolvedAppCredential(appId, "secret-1234567890", 1L, 1, IpPolicy.off())));
        TenantContext.set(new TenantInfo(1L, "demo-app", "trace-1", "zh-CN"));
        AtomicInteger passed = new AtomicInteger();

        MockHttpServletResponse first = new MockHttpServletResponse();
        appFilter.doFilter(request(), first, (req, res) -> passed.incrementAndGet());
        MockHttpServletResponse second = new MockHttpServletResponse();
        appFilter.doFilter(request(), second, (req, res) -> passed.incrementAndGet());

        assertEquals(1, passed.get());
        assertEquals(200, first.getStatus());
        assertEquals("1", first.getHeader("X-RateLimit-Limit"), "回显的是生效配额，不是默认值");
        assertEquals(429, second.getStatus());
    }

    @Test
    void appQpsZeroFallsBackToDefault() throws Exception {
        RateLimitFilter appFilter = new RateLimitFilter(
                new OpenApiProperties(
                        List.of(),
                        300,
                        Duration.ofMinutes(5),
                        3,
                        "memory",
                        "X-App-Id",
                        "X-Timestamp",
                        "X-Nonce",
                        "X-Signature",
                        List.of()),
                new InMemoryTenantRateLimiter(),
                null,
                new ObjectMapper(),
                appId -> Optional.of(new ResolvedAppCredential(appId, "secret-1234567890", 1L, 0, IpPolicy.off())));
        TenantContext.set(new TenantInfo(1L, "demo-app", "trace-1", "zh-CN"));

        MockHttpServletResponse response = new MockHttpServletResponse();
        appFilter.doFilter(request(), response, (req, res) -> {});

        assertEquals("3", response.getHeader("X-RateLimit-Limit"), "应用级 0 表示不覆盖");
    }

    private MockHttpServletRequest request() {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/openapi/v1/qa/ask");
        request.setContent("{}".getBytes(StandardCharsets.UTF_8));
        return request;
    }
}
