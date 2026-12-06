package com.faqplatform.tenant.web;

import com.faqplatform.core.context.TenantContext;
import com.faqplatform.core.context.TenantInfo;
import com.faqplatform.core.context.TraceIds;
import com.faqplatform.core.exception.BizException;
import com.faqplatform.core.exception.ErrorCode;
import com.faqplatform.core.id.SnowflakeIds;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Locale;
import org.slf4j.MDC;
import org.springframework.util.StringUtils;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * 通用租户上下文过滤器（order=0）。
 * <p>/openapi/** 不经过本过滤器：其租户身份必须由签名凭据决定，禁止信任请求头中的租户标识。</p>
 * <p>/api/** 也不经过本过滤器：管理端身份由 {@link AdminAuthFilter} 用令牌解析，同样不信任请求头。</p>
 */
public class TenantContextFilter extends OncePerRequestFilter {

    private static final String TRACE_KEY = "traceId";

    private final TenantProperties properties;

    public TenantContextFilter(TenantProperties properties) {
        this.properties = properties;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String uri = request.getRequestURI();
        if (uri == null) {
            return true;
        }
        // 开放接口租户身份由签名凭据决定；管理端身份由令牌决定，均不信任请求头租户标识
        return uri.startsWith("/openapi/") || uri.startsWith("/api/");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        boolean created = false;
        try {
            if (TenantContext.get() == null) {
                Long tenantId = parseTenantId(request.getHeader(properties.tenantHeader()));
                if (tenantId != null) {
                    String appId = trimToNull(request.getHeader(properties.appHeader()));
                    String traceId = TraceIds.currentOrHeader(request.getHeader(properties.traceHeader()));
                    Locale locale = request.getLocale();
                    TenantContext.set(new TenantInfo(
                            tenantId, appId, traceId, locale == null ? "zh-CN" : locale.toLanguageTag()));
                    MDC.put(TRACE_KEY, traceId);
                    created = true;
                }
            }
            chain.doFilter(request, response);
        } finally {
            if (created) {
                MDC.remove(TRACE_KEY);
                TenantContext.clear();
            }
        }
    }

    private Long parseTenantId(String value) {
        if (!StringUtils.hasText(value)) {
            return null;
        }
        try {
            return Long.valueOf(value.trim());
        } catch (NumberFormatException ex) {
            throw new BizException(ErrorCode.PARAM_INVALID, "租户标识格式非法");
        }
    }

    private String trimToNull(String value) {
        return StringUtils.hasText(value) ? value.trim() : null;
    }

    private String resolveTraceId(String header) {
        return StringUtils.hasText(header) ? header.trim() : SnowflakeIds.nextString();
    }
}
