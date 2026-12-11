package com.faqplatform.tenant.web;

import com.faqplatform.core.context.TenantContext;
import com.faqplatform.core.context.TenantInfo;
import com.faqplatform.core.context.TraceIds;
import com.faqplatform.core.exception.BizException;
import com.faqplatform.core.exception.ErrorCode;
import com.faqplatform.core.id.SnowflakeIds;
import com.faqplatform.core.tenant.TenantGuard;
import com.faqplatform.core.web.ApiResponse;
import com.faqplatform.core.web.ErrorCodeStatus;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.http.MediaType;
import org.springframework.util.StringUtils;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * 管理端鉴权过滤器。
 * <p>管理端身份只来自令牌：令牌校验通过后，用令牌绑定的租户覆盖上下文，
 * 请求头中的租户标识不再作为身份来源，仅用于一致性校验。</p>
 * <p>order=5，晚于通用租户过滤器、早于控制器；/openapi/** 由签名过滤器负责，不经过本过滤器。</p>
 */
public class AdminAuthFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(AdminAuthFilter.class);

    private static final String TRACE_KEY = "traceId";

    private final AdminProperties adminProperties;
    private final AdminTokenResolver tokenResolver;
    private final TenantProperties tenantProperties;
    private final TenantGuard tenantGuard;
    private final ObjectMapper objectMapper;

    /** 只用配置文件里的令牌（没有数据源时的形态，也为已有测试保留）。 */
    public AdminAuthFilter(
            AdminProperties adminProperties,
            TenantProperties tenantProperties,
            TenantGuard tenantGuard,
            ObjectMapper objectMapper) {
        this(adminProperties, adminProperties::find, tenantProperties, tenantGuard, objectMapper);
    }

    public AdminAuthFilter(
            AdminProperties adminProperties,
            AdminTokenResolver tokenResolver,
            TenantProperties tenantProperties,
            TenantGuard tenantGuard,
            ObjectMapper objectMapper) {
        this.adminProperties = adminProperties;
        this.tokenResolver = tokenResolver;
        this.tenantProperties = tenantProperties;
        this.tenantGuard = tenantGuard;
        this.objectMapper = objectMapper;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String uri = request.getRequestURI();
        // 平台端接口由 PlatformAuthFilter 独立鉴权，这里让路，避免两套令牌互相要求；
        // 门户口令由 ConsoleAuthFilter 负责，用的不是运维令牌，同样让路；
        // /api/v1/admin/auth/** 是「用账号密码换令牌」的入口，此刻还没有令牌可用，必须放行。
        return uri == null
                || !uri.startsWith("/api/")
                || uri.startsWith("/api/v1/admin/auth/")
                || uri.startsWith("/api/v1/platform/")
                || uri.startsWith("/api/v1/console/");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (!adminProperties.enabled()) {
            log.warn("管理端鉴权已关闭（faq.admin.enabled=false），管理端接口按未开放处理");
            writeError(response, ErrorCode.NOT_FOUND, "管理端接口未开放");
            return;
        }

        String traceId = TraceIds.currentOrHeader(request.getHeader(tenantProperties.traceHeader()));
        TenantInfo previous = TenantContext.get();
        TraceIds.put(traceId);
        TenantContext.set(new TenantInfo(null, null, traceId, resolveLocale(request)));
        try {
            AdminProperties.AdminToken token = tokenResolver
                    .find(request.getHeader(adminProperties.tokenHeader()))
                    .orElse(null);
            if (token == null) {
                writeError(response, ErrorCode.AUTH_SIGN_INVALID, "缺少或无效的管理端令牌");
                return;
            }
            if (token.tenantId() == null) {
                log.error("管理端令牌未绑定租户，拒绝请求：appRole={}", token.role());
                writeError(response, ErrorCode.AUTH_SIGN_INVALID, "管理端令牌未绑定租户");
                return;
            }
            String headerTenant = request.getHeader(tenantProperties.tenantHeader());
            if (adminProperties.rejectTenantHeader()
                    && StringUtils.hasText(headerTenant)
                    && !headerTenant.trim().equals(String.valueOf(token.tenantId()))) {
                log.warn("[tenant={}] 请求头租户与令牌绑定租户不一致，已拒绝", token.tenantId());
                writeError(response, ErrorCode.TENANT_DISABLED, "请求头租户与令牌不一致");
                return;
            }
            if (tenantGuard != null) {
                tenantGuard.requireActive(token.tenantId());
            }
            if (token.readonly() && !isReadMethod(request.getMethod())) {
                log.warn(
                        "[tenant={}] 只读令牌尝试写操作，已拒绝：{} {}",
                        token.tenantId(),
                        request.getMethod(),
                        request.getRequestURI());
                writeError(response, ErrorCode.ACCESS_DENIED, "只读令牌不允许执行写操作");
                return;
            }
            TenantContext.set(new TenantInfo(token.tenantId(), token.displayName(), traceId, resolveLocale(request)));
            chain.doFilter(request, response);
        } catch (BizException ex) {
            writeError(response, ex.errorCode(), ex.getMessage());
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

    private String resolveTraceId(String header) {
        return StringUtils.hasText(header) ? header.trim() : SnowflakeIds.nextString();
    }

    private String resolveLocale(HttpServletRequest request) {
        Locale locale = request.getLocale();
        return locale == null ? "zh-CN" : locale.toLanguageTag();
    }

    private boolean isReadMethod(String method) {
        return "GET".equalsIgnoreCase(method) || "HEAD".equalsIgnoreCase(method);
    }
}
