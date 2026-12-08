package com.faqplatform.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;

/**
 * 管理台页面（{@code /admin/} 前端工程与兼容入口 {@code /admin.html}）的开关装配。
 *
 * <p>页面随 jar 发布，用一个只作用于管理台路径的过滤器决定是否对外可见：
 * {@code faq.admin-ui.enabled=false} 时返回 404，其它静态资源与接口不受影响。
 * 放在最前面的顺序是为了在静态资源处理之前就短路。</p>
 */
@Configuration
public class AdminUiConfig {

    @Bean
    public FilterRegistrationBean<AdminUiGateFilter> adminUiGateFilter(
            @Value("${faq.admin-ui.enabled:true}") boolean enabled) {
        FilterRegistrationBean<AdminUiGateFilter> bean = new FilterRegistrationBean<>(new AdminUiGateFilter(enabled));
        bean.addUrlPatterns("/admin", "/admin/*", "/admin.html");
        bean.setOrder(Ordered.HIGHEST_PRECEDENCE);
        return bean;
    }
}
