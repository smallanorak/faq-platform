package com.faqplatform.tenant.web;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.faqplatform.core.context.TenantContext;
import com.faqplatform.core.context.TenantInfo;
import com.faqplatform.core.exception.ErrorCode;
import com.faqplatform.core.id.SnowflakeIds;
import com.faqplatform.core.web.ApiResponse;
import com.faqplatform.core.web.ErrorCodeStatus;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.http.MediaType;
import org.springframework.util.StringUtils;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * 平台端鉴权过滤器：/api/v1/platform/** 专用。
 * <p>order=4，早于 {@link AdminAuthFilter}（=5）。平台请求不绑租户上下文，
 * 由具体接口自行决定作用在哪个租户上。</p>
 */
public class PlatformAuthFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(PlatformAuthFilter.class);

    private static final String PREFIX = "/api/v1/platform/";

    private static final String TRACE_KEY = "traceId";

    private final PlatformProperties platformProperties;
    private final ObjectMapper objectMapper;

    public PlatformAuthFilter(PlatformProperties platformProperties, ObjectMapper objectMapper) {
        this.platformProperties = platformProperties;
        this.objectMapper = objectMapper;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String uri = request.getRequestURI();
        return uri == null || !uri.startsWith(PREFIX);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        PlatformProperties.PlatformToken token =
                platformProperties.find(request.getHeader(platformProperties.tokenHeader())).orElse(null);
        if (token == null) {
            writeError(response, ErrorCode.AUTH_SIGN_INVALID, "缺少或无效的平台端令牌");
            return;
        }
        TenantInfo previous = TenantContext.get();
        String traceId = StringUtils.hasText(request.getHeader("X-Trace-Id"))
                ? request.getHeader("X-Trace-Id").trim()
                : SnowflakeIds.nextString();
        MDC.put(TRACE_KEY, traceId);
        // appId 复用为「调用方标识」，平台接口的审计与日志都靠它区分是谁在治理
        TenantContext.set(new TenantInfo(null, token.displayName(), traceId, "zh-CN"));
        try {
            log.debug("平台接口调用：{} {} by {}", request.getMethod(), request.getRequestURI(),
                    token.displayName());
            chain.doFilter(request, response);
        } finally {
            if (previous == null) {
                TenantContext.clear();
                MDC.remove(TRACE_KEY);
            } else {
                TenantContext.set(previous);
            }
        }
    }

    private void writeError(HttpServletResponse response, ErrorCode code, String message) throws IOException {
        response.setStatus(ErrorCodeStatus.of(code).value());
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.getWriter().write(objectMapper.writeValueAsString(ApiResponse.fail(code, message)));
    }
}
