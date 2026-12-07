package com.faqplatform.openapi.web;

import com.faqplatform.core.context.TenantContext;
import com.faqplatform.core.context.TenantInfo;
import com.faqplatform.core.exception.BizException;
import com.faqplatform.core.exception.ErrorCode;
import com.faqplatform.core.tenant.TenantGuard;
import com.faqplatform.core.web.ApiResponse;
import com.faqplatform.core.web.ErrorCodeStatus;
import com.faqplatform.openapi.config.OpenApiProperties;
import com.faqplatform.openapi.support.AppCredentialResolver;
import com.faqplatform.openapi.support.ResolvedAppCredential;
import com.faqplatform.openapi.support.TenantRateLimiter;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * 开放接口限流过滤器（order=15，晚于签名过滤器）。
 * <p>配额优先级：应用级 {@code tenant_app.max_qps} &gt; 租户 {@code tenant.max_qps} &gt; 配置默认值。
 * 应用级为 0 表示不覆盖，因此历史数据与配置文件凭据的行为完全不变。</p>
 * <p>每个请求会解析一次凭据（缓存命中时只是一次 Map 读取），换来"改配额无需等待缓存重建"。</p>
 */
public class RateLimitFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(RateLimitFilter.class);

    private final OpenApiProperties properties;
    private final TenantRateLimiter rateLimiter;
    private final TenantGuard tenantGuard;
    private final ObjectMapper objectMapper;
    /** 可为 null：无数据源时只能按租户/默认配额限流。 */
    private final AppCredentialResolver credentialResolver;

    public RateLimitFilter(
            OpenApiProperties properties,
            TenantRateLimiter rateLimiter,
            TenantGuard tenantGuard,
            ObjectMapper objectMapper) {
        this(properties, rateLimiter, tenantGuard, objectMapper, null);
    }

    public RateLimitFilter(
            OpenApiProperties properties,
            TenantRateLimiter rateLimiter,
            TenantGuard tenantGuard,
            ObjectMapper objectMapper,
            AppCredentialResolver credentialResolver) {
        this.properties = properties;
        this.rateLimiter = rateLimiter;
        this.tenantGuard = tenantGuard;
        this.objectMapper = objectMapper;
        this.credentialResolver = credentialResolver;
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
            qps = resolveQps(info.tenantId(), info.appId());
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

    private int resolveQps(Long tenantId, String appId) {
        int appQps = appQps(appId);
        if (appQps > 0) {
            return appQps;
        }
        int qps = properties.defaultQps();
        if (tenantGuard != null) {
            int tenantQps = tenantGuard.requireActive(tenantId).maxQps();
            if (tenantQps > 0) {
                qps = tenantQps;
            }
        }
        return qps <= 0 ? properties.defaultQps() : qps;
    }

    /** 应用级配额；解析失败或未配置（0）都退回租户/默认配额，不影响主链路。 */
    private int appQps(String appId) {
        if (credentialResolver == null || appId == null || appId.isBlank()) {
            return 0;
        }
        try {
            return credentialResolver
                    .resolve(appId)
                    .map(ResolvedAppCredential::maxQps)
                    .orElse(0);
        } catch (RuntimeException ex) {
            log.debug("读取应用配额失败，回退租户配额：appId={}, cause={}", appId, ex.toString());
            return 0;
        }
    }

    private void writeError(HttpServletResponse response, ErrorCode code, String message) throws IOException {
        response.setStatus(ErrorCodeStatus.of(code).value());
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.getWriter().write(objectMapper.writeValueAsString(ApiResponse.fail(code, message)));
    }
}
