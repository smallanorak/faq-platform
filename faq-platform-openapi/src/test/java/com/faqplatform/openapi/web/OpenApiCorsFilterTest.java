package com.faqplatform.openapi.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import com.faqplatform.openapi.config.OpenApiProperties;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

/**
 * CORS 过滤器测试：白名单命中放行并回写头，未命中不写头，预检短路返回。
 */
class OpenApiCorsFilterTest {

    private static OpenApiProperties properties(List<String> origins) {
        return new OpenApiProperties(
                List.of(),
                300,
                Duration.ofMinutes(5),
                20,
                "memory",
                "X-App-Id",
                "X-Timestamp",
                "X-Nonce",
                "X-Signature",
                origins);
    }

    private static MockHttpServletRequest request(String origin, String method) {
        MockHttpServletRequest request = new MockHttpServletRequest(method, "/openapi/v1/qa/ask");
        if (origin != null) {
            request.addHeader("Origin", origin);
        }
        return request;
    }

    @Test
    void passesThroughWithoutOriginHeader() throws Exception {
        OpenApiCorsFilter filter = new OpenApiCorsFilter(properties(List.of("http://a.example")));
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicInteger passed = new AtomicInteger();

        filter.doFilter(request(null, "POST"), response, (req, res) -> passed.incrementAndGet());

        assertEquals(1, passed.get());
        assertNull(response.getHeader("Access-Control-Allow-Origin"));
    }

    @Test
    void addsCorsHeadersWhenOriginAllowed() throws Exception {
        OpenApiCorsFilter filter = new OpenApiCorsFilter(properties(List.of("http://a.example")));
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicInteger passed = new AtomicInteger();

        filter.doFilter(request("http://a.example", "POST"), response, (req, res) -> passed.incrementAndGet());

        assertEquals(1, passed.get());
        assertEquals("http://a.example", response.getHeader("Access-Control-Allow-Origin"));
    }

    @Test
    void skipsCorsWhenOriginNotAllowed() throws Exception {
        OpenApiCorsFilter filter = new OpenApiCorsFilter(properties(List.of("http://a.example")));
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicInteger passed = new AtomicInteger();

        filter.doFilter(request("http://evil.example", "POST"), response, (req, res) -> passed.incrementAndGet());

        assertEquals(1, passed.get());
        assertNull(response.getHeader("Access-Control-Allow-Origin"));
    }

    @Test
    void shortCircuitsPreflight() throws Exception {
        OpenApiCorsFilter filter = new OpenApiCorsFilter(properties(List.of("http://a.example")));
        MockHttpServletRequest request = request("http://a.example", "OPTIONS");
        request.addHeader("Access-Control-Request-Method", "POST");
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicInteger passed = new AtomicInteger();

        filter.doFilter(request, response, (req, res) -> passed.incrementAndGet());

        assertEquals(0, passed.get(), "预检请求不应进入签名过滤器");
        assertEquals(204, response.getStatus());
        assertEquals("http://a.example", response.getHeader("Access-Control-Allow-Origin"));
    }

    @Test
    void wildcardAllowsAnyOrigin() throws Exception {
        OpenApiCorsFilter filter = new OpenApiCorsFilter(properties(List.of("*")));
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request("http://anything.example", "POST"), response, (req, res) -> {});

        assertEquals("*", response.getHeader("Access-Control-Allow-Origin"));
    }

    @Test
    void emptyWhitelistDisablesCors() throws Exception {
        OpenApiCorsFilter filter = new OpenApiCorsFilter(properties(List.of()));
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicInteger passed = new AtomicInteger();

        filter.doFilter(request("http://a.example", "POST"), response, (req, res) -> passed.incrementAndGet());

        assertEquals(1, passed.get());
        assertNull(response.getHeader("Access-Control-Allow-Origin"));
    }
}
