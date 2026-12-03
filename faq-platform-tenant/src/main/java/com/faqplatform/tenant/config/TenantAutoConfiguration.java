package com.faqplatform.tenant.config;

import com.faqplatform.tenant.isolation.RowIsolationStrategy;
import com.faqplatform.tenant.isolation.TenantIsolationStrategy;
import com.faqplatform.tenant.web.TenantContextFilter;
import com.faqplatform.tenant.web.TenantProperties;
import jakarta.servlet.Filter;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;

/**
 * 租户模块自动装配：上下文过滤器（最先执行）与隔离策略。
 */
@AutoConfiguration
@EnableConfigurationProperties(TenantProperties.class)
public class TenantAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    public TenantIsolationStrategy tenantIsolationStrategy() {
        return new RowIsolationStrategy();
    }

    @Bean
    @ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
    public FilterRegistrationBean<Filter> tenantContextFilter(TenantProperties properties) {
        FilterRegistrationBean<Filter> registration = new FilterRegistrationBean<>();
        registration.setFilter(new TenantContextFilter(properties));
        registration.addUrlPatterns("/*");
        registration.setName("tenantContextFilter");
        registration.setOrder(0);
        return registration;
    }
}
