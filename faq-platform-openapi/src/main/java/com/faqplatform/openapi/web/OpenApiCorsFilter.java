package com.faqplatform.openapi.web;

import com.faqplatform.openapi.config.OpenApiProperties;
import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.List;

/**
 * 开放接口的 CORS 白名单过滤器，仅供浏览器端挂件直连开放接口使用。
 *
 * <p>默认不注册（{@code faq.openapi.cors-allowed-origins} 为空）：CORS 是放宽同源策略的安全面，
 * 不是默认能力，第三方页面默认应走同源签名代理。只有明确列出 Origin 后才放行，且不携带凭据。</p>
 *
 * <p>必须在签名过滤器之前执行，并对 OPTIONS 预检短路返回——预检请求不带签名头，
 * 落到签名过滤器会被误判为 401，浏览器端整个请求链路就断了。</p>
 */
public class OpenApiCorsFilter implements Filter {

    static final String ALLOW_HEADERS = "Content-Type, X-App-Id, X-Timestamp, X-Nonce, X-Signature, Idempotency-Key";

    static final String ALLOW_METHODS = "POST, OPTIONS";

    static final long PREFLIGHT_MAX_AGE_SECONDS = 600;

    private final List<String> allowedOrigins;

    public OpenApiCorsFilter(OpenApiProperties properties) {
        this.allowedOrigins = properties.corsAllowedOrigins();
    }

    @Override
    public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain)
            throws IOException, ServletException {
        if (!(request instanceof HttpServletRequest httpRequest)
                || !(response instanceof HttpServletResponse httpResponse)) {
            chain.doFilter(request, response);
            return;
        }
        String origin = httpRequest.getHeader("Origin");
        if (origin == null || origin.isBlank()) {
            chain.doFilter(request, response);
            return;
        }
        if (!matches(origin)) {
            chain.doFilter(request, response);
            return;
        }
        boolean wildcard = allowedOrigins.contains("*");
        httpResponse.setHeader("Access-Control-Allow-Origin", wildcard ? "*" : origin);
        httpResponse.setHeader("Vary", "Origin");
        httpResponse.setHeader("Access-Control-Allow-Headers", ALLOW_HEADERS);
        httpResponse.setHeader("Access-Control-Allow-Methods", ALLOW_METHODS);
        httpResponse.setHeader("Access-Control-Max-Age", String.valueOf(PREFLIGHT_MAX_AGE_SECONDS));
        if ("OPTIONS".equalsIgnoreCase(httpRequest.getMethod())
                && httpRequest.getHeader("Access-Control-Request-Method") != null) {
            httpResponse.setStatus(HttpServletResponse.SC_NO_CONTENT);
            return;
        }
        chain.doFilter(request, response);
    }

    private boolean matches(String origin) {
        if (allowedOrigins == null || allowedOrigins.isEmpty()) {
            return false;
        }
        for (String allowed : allowedOrigins) {
            if ("*".equals(allowed)) {
                return true;
            }
            if (allowed != null && allowed.equalsIgnoreCase(origin)) {
                return true;
            }
        }
        return false;
    }
}
