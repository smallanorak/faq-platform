package com.faqplatform.config;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/**
 * 管理台页面开关：{@code faq.admin-ui.enabled=false} 时 {@code /admin.html} 直接返回 404。
 *
 * <p>页面是公开静态资源，本身不含业务数据，但没有令牌调不通任何接口。私有化交付时若不希望
 * 页面被人直接打开，关掉这个开关即可。返回 404 而不是 403，避免向扫描者暴露该路径存在。</p>
 */
public class AdminUiGateFilter extends OncePerRequestFilter {

    /** 受控的页面路径，只精确匹配这一个，不影响其它静态资源。 */
    private static final String PAGE = "/admin.html";

    private final boolean enabled;

    public AdminUiGateFilter(boolean enabled) {
        this.enabled = enabled;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain chain) throws ServletException, IOException {
        if (!enabled && PAGE.equals(request.getRequestURI())) {
            response.sendError(HttpServletResponse.SC_NOT_FOUND);
            return;
        }
        chain.doFilter(request, response);
    }
}
