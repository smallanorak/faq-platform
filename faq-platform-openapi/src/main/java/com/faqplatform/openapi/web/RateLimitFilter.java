package com.faqplatform.openapi.web;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.faqplatform.core.context.TenantContext;
import com.faqplatform.core.context.TenantInfo;
import com.faqplatform.core.exception.BizException;
import com.faqplatform.core.exception.ErrorCode;
import com.faqplatform.core.tenant.TenantGuard;
import com.faqplatform.core.web.ApiResponse;
import com.faqplatform.core.web.ErrorCodeStatus;
import com.faqplatform.openapi.config.OpenApiProperties;
import com.faqplatform.openapi.support.TenantRateLimiter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * 开放接口限流过滤器（order=15，晚于签名过滤器）。
 * <p>限流维度为「租户 + 应用」，配额取自 tenant 表 {@code max_qps}；取不到时用配置默认值。</p>
 */
public class RateLimitFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(RateLimitFilter.class);

    private final OpenApiProperties properties;
    private final TenantRateLimiter rateLimiter;
    private final TenantGuard tenantGuard;
    private final ObjectMapper objectMapper;

    public RateLimitFilter(OpenApiProperties properties, TenantRateLimiter rateLimiter,
                           TenantGuard tenantGuard, ObjectMapper objectMapper) {
        this.properties = properties;
        this.rateLimiter = rateLimiter;
        this.tenantGuard = tenantGuard;
        this.objectMapper = objectMapper;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String uri = request.getRequestURI();
        return uri == null || !uri.startsWith("/openapi/");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        TenantInfo info = TenantContext.get();
        if (info == null || info.tenantId() == null) {
            // 签名过滤器未写入上下文，说明请求没有通过鉴权，交给后续链路处理
            chain.doFilter(request, response);
            return;
        }
        int qps;
        try {
            qps = resolveQps(info.tenantId());
        } catch (BizException ex) {
            writeError(response, ex.errorCode(), ex.getMessage());
            return;
        }
        String key = info.tenantId() + ":" + (info.appId() == null ? "-" : info.appId());
        if (!rateLimiter.tryAcquire(key, qps)) {
            log.warn("[tenant={}][app={}] 触发限流，配额 {} QPS", info.tenantId(), info.appId(), qps);
            response.setHeader("Retry-After", "1");
            writeError(response, ErrorCode.RATE_LIMITED, ErrorCode.RATE_LIMITED.message());
            return;
        }
        response.setHeader("X-RateLimit-Limit", String.valueOf(qps));
        chain.doFilter(request, response);
    }

    private int resolveQps(Long tenantId) {
        int qps = properties.defaultQps();
        if (tenantGuard != null) {
            int tenantQps = tenantGuard.requireActive(tenantId).maxQps();
            if (tenantQps > 0) {
                qps = tenantQps;
            }
        }
        return qps <= 0 ? properties.defaultQps() : qps;
    }

    private void writeError(HttpServletResponse response, ErrorCode code, String message) throws IOException {
        response.setStatus(ErrorCodeStatus.of(code).value());
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.getWriter().write(objectMapper.writeValueAsString(ApiResponse.fail(code, message)));
    }
}
