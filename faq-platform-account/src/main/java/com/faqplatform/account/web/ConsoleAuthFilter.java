package com.faqplatform.account.web;

import com.faqplatform.account.config.ConsoleProperties;
import com.faqplatform.account.service.SessionService;
import com.faqplatform.core.context.TenantContext;
import com.faqplatform.core.context.TenantInfo;
import com.faqplatform.core.context.TraceIds;
import com.faqplatform.core.exception.BizException;
import com.faqplatform.core.exception.ErrorCode;
import com.faqplatform.core.tenant.TenantGuard;
import com.faqplatform.core.web.ApiResponse;
import com.faqplatform.core.web.ErrorCodeStatus;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.http.MediaType;
import org.springframework.util.StringUtils;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * 门户口令会话鉴权过滤器。
 *
 * <p>只作用于 {@code /api/v1/console/**}，与 {@code AdminAuthFilter} 的令牌体系并行：
 * 运维令牌进不了门户，门户会话也进不了 {@code /api/v1/tenant/**}。租户身份只来自会话，
 * 请求头里的 X-Tenant-Id 一律忽略，杜绝越权切换租户。</p>
 *
 * <p>CSRF：采用双提交。登录时同时下发会话 Cookie（HttpOnly）与 CSRF Cookie（可读），
 * 写请求要求 {@code X-CSRF-Token} 与 Cookie 一致；任一缺失直接拒绝，避免前端漏带时静默放行。</p>
 */
public class ConsoleAuthFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(ConsoleAuthFilter.class);

    /** 控制器用它取当前登录账号，避免再从会话反查一次。 */
    public static final String USER_ID_ATTR = "console.userId";

    private static final Set<String> PUBLIC_PATHS = Set.of(
            "/api/v1/console/auth/sms/send",
            "/api/v1/console/auth/client-ip",
            "/api/v1/console/auth/register",
            "/api/v1/console/auth/login",
            "/api/v1/console/auth/reset-password");

    private final ConsoleProperties properties;
    private final SessionService sessionService;
    private final TenantGuard tenantGuard;
    private final ObjectMapper objectMapper;

    public ConsoleAuthFilter(
            ConsoleProperties properties,
            SessionService sessionService,
            TenantGuard tenantGuard,
            ObjectMapper objectMapper) {
        this.properties = properties;
        this.sessionService = sessionService;
        this.tenantGuard = tenantGuard;
        this.objectMapper = objectMapper;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String uri = request.getRequestURI();
        if (uri == null || !uri.startsWith("/api/v1/console/")) {
            return true;
        }
        return PUBLIC_PATHS.contains(uri);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (!properties.enabled()) {
            writeError(response, ErrorCode.NOT_FOUND, "门户未启用");
            return;
        }
        String token = readCookie(request, properties.cookieName());
        Optional<SessionService.SessionRow> session = sessionService.resolve(token);
        if (session.isEmpty()) {
            writeError(response, ErrorCode.USR_LOGIN_REQUIRED, "请先登录");
            return;
        }
        SessionService.SessionRow row = session.get();
        TenantInfo previous = TenantContext.get();
        String traceId = TraceIds.currentOrHeader(request.getHeader(TraceIds.HEADER));
        TraceIds.put(traceId);
        TenantContext.set(new TenantInfo(row.tenantId(), null, traceId, locale(request)));
        try {
            if (tenantGuard != null) {
                tenantGuard.requireActive(row.tenantId());
            }
            if (row.demo() && !isReadOnly(request.getMethod()) && !isLogout(request)) {
                // 演示账号在过滤器这一层统一拦，避免每个写接口各写一遍权限判断而漏掉一个
                writeError(response, ErrorCode.USR_DEMO_READONLY, "演示账号为只读，注册后可使用完整功能");
                return;
            }
            if (!checkCsrf(request, response)) {
                writeError(response, ErrorCode.ACCESS_DENIED, "CSRF 校验失败，请刷新页面重试");
                return;
            }
            sessionService.renewIfDue(row);
            request.setAttribute(USER_ID_ATTR, row.userId());
            chain.doFilter(request, response);
        } catch (BizException ex) {
            writeError(response, ex.errorCode(), ex.getMessage());
        } finally {
            if (previous == null) {
                TenantContext.clear();
                MDC.remove("traceId");
            } else {
                TenantContext.set(previous);
            }
        }
    }

    /**
     * @return true 表示只读方法。演示账号除查询外一律拒绝，包括退出登录之外的写操作。
     */
    private static boolean isReadOnly(String method) {
        return "GET".equalsIgnoreCase(method) || "HEAD".equalsIgnoreCase(method) || "OPTIONS".equalsIgnoreCase(method);
    }

    /** 退出登录本身是写方法，但演示账号必须能退。 */
    private static boolean isLogout(HttpServletRequest request) {
        return request.getRequestURI().endsWith("/auth/logout");
    }

    /**
     * @return true 表示通过。只对写方法校验；Cookie 或 Header 缺失一律拒绝，避免浏览器端 CSRF 双提交失效时静默放行。
     */
    private boolean checkCsrf(HttpServletRequest request, HttpServletResponse response) {
        if (isReadOnly(request.getMethod())) {
            return true;
        }
        String cookieToken = readCookie(request, properties.csrfCookieName());
        String headerToken = request.getHeader("X-CSRF-Token");
        if (!StringUtils.hasText(cookieToken) || !StringUtils.hasText(headerToken)) {
            log.warn("写请求缺少 CSRF Cookie/Header：{} {}", request.getMethod(), request.getRequestURI());
            return false;
        }
        return cookieToken.equals(headerToken);
    }

    private static String readCookie(HttpServletRequest request, String name) {
        Cookie[] cookies = request.getCookies();
        if (cookies == null) {
            return null;
        }
        for (Cookie cookie : cookies) {
            if (name.equals(cookie.getName())) {
                return cookie.getValue();
            }
        }
        return null;
    }

    private void writeError(HttpServletResponse response, ErrorCode code, String message) throws IOException {
        response.setStatus(ErrorCodeStatus.of(code).value());
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.getWriter().write(objectMapper.writeValueAsString(ApiResponse.fail(code, message)));
    }

    private String locale(HttpServletRequest request) {
        Locale resolved = request.getLocale();
        return resolved == null ? "zh-CN" : resolved.toLanguageTag();
    }
}
