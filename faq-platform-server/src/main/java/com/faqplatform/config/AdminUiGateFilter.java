package com.faqplatform.config;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Set;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * 页面开关：{@code faq.admin-ui.enabled=false} 时受控页面直接返回 404。
 *
 * <p>页面是公开静态资源，本身不含业务数据，但没有令牌调不通任何接口。私有化交付时若不希望
 * 页面被人直接打开，关掉这个开关即可。返回 404 而不是 403，避免向扫描者暴露该路径存在。</p>
 *
 * <p>受控范围包含 {@code /demo.html}：它内置演示用的 appId / secret，打开就能签名调开放接口。
 * 只关管理台而留着演示页，等于把后门留在了前门旁边。</p>
 */
public class AdminUiGateFilter extends OncePerRequestFilter {

    /** 受控页面：管理台前端入口与兼容入口，以及内置凭据的演示页。 */
    private static final Set<String> PAGES =
            Set.of("/admin", "/admin/", "/admin/index.html", "/admin.html", "/demo.html");

    private final boolean enabled;

    public AdminUiGateFilter(boolean enabled) {
        this.enabled = enabled;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (!enabled && isControlledPage(request.getRequestURI())) {
            response.sendError(HttpServletResponse.SC_NOT_FOUND);
            return;
        }
        chain.doFilter(request, response);
    }

    private static boolean isControlledPage(String path) {
        if (PAGES.contains(path)) {
            return true;
        }
        // history 路由只拦页面路径；/admin/assets/** 下的 JS/CSS 仍按静态资源返回。
        return path.startsWith("/admin/") && !path.startsWith("/admin/assets/") && !path.contains(".");
    }
}
