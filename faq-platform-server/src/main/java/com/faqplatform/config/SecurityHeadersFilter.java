package com.faqplatform.config;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * 按路径下发安全响应头：管理台收紧 CSP，API 禁止嵌入，挂件脚本允许第三方站点加载。
 *
 * <p>管理台与 {@code admin.html} 仍有内联脚本，短期保留 {@code unsafe-inline}；
 * 挂件 JS 不设 {@code frame-ancestors}，否则第三方页面无法嵌入。</p>
 */
public class SecurityHeadersFilter extends OncePerRequestFilter {

    private static final String CONSOLE_CSP = "default-src 'self'; script-src 'self' 'unsafe-inline'; "
            + "style-src 'self' 'unsafe-inline'; img-src 'self' data:; connect-src 'self'; "
            + "frame-ancestors 'none'; base-uri 'self'; form-action 'self'";

    private static final String WIDGET_CSP = "default-src 'self'; script-src 'self' 'unsafe-inline'; "
            + "style-src 'self' 'unsafe-inline'; img-src 'self' data:; connect-src 'self'; "
            + "base-uri 'self'; form-action 'self'";

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        String path = request.getRequestURI();
        if (isConsole(path)) {
            response.setHeader("Content-Security-Policy", CONSOLE_CSP);
            response.setHeader("X-Frame-Options", "DENY");
            response.setHeader("X-Content-Type-Options", "nosniff");
            response.setHeader("Referrer-Policy", "no-referrer");
        } else if (isWidget(path)) {
            response.setHeader("Content-Security-Policy", WIDGET_CSP);
            response.setHeader("X-Content-Type-Options", "nosniff");
            response.setHeader("Referrer-Policy", "no-referrer");
        } else if (isApi(path)) {
            response.setHeader("X-Frame-Options", "DENY");
            response.setHeader("X-Content-Type-Options", "nosniff");
            response.setHeader("Referrer-Policy", "no-referrer");
        }
        filterChain.doFilter(request, response);
    }

    private static boolean isConsole(String path) {
        return path.equals("/admin")
                || path.startsWith("/admin/")
                || path.equals("/admin.html")
                || path.equals("/demo.html")
                || path.equals("/console")
                || path.startsWith("/console/");
    }

    private static boolean isWidget(String path) {
        return path.startsWith("/widget/");
    }

    private static boolean isApi(String path) {
        return path.startsWith("/api/") || path.startsWith("/openapi/");
    }
}
