package com.faqplatform.tenant.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.faqplatform.core.tenant.TenantGuard;
import com.faqplatform.tenant.isolation.RowIsolationStrategy;
import com.faqplatform.tenant.isolation.TenantIsolationStrategy;
import com.faqplatform.tenant.registry.JdbcTenantRegistry;
import com.faqplatform.tenant.web.AdminAuthFilter;
import com.faqplatform.tenant.web.AdminProperties;
import com.faqplatform.tenant.web.TenantContextFilter;
import com.faqplatform.tenant.web.TenantProperties;
import jakarta.servlet.Filter;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.JdbcTemplate;

import javax.sql.DataSource;
import java.time.Duration;

/**
 * 租户模块自动装配：上下文过滤器、管理端鉴权过滤器、隔离策略与租户注册表。
 */
@AutoConfiguration(after = DataSourceAutoConfiguration.class)
@EnableConfigurationProperties({TenantProperties.class, AdminProperties.class})
public class TenantAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    public TenantIsolationStrategy tenantIsolationStrategy() {
        return new RowIsolationStrategy();
    }

    /**
     * 租户守卫：直接从数据源建 JdbcTemplate，避免与业务模块的 JdbcTemplate 产生装配顺序耦合。
     * <p>缓存时长可配 {@code faq.tenant.cache-ttl}：多实例部署时它就是「停用租户」的生效延迟。</p>
     */
    @Bean
    @ConditionalOnBean(DataSource.class)
    @ConditionalOnMissingBean
    public TenantGuard tenantGuard(DataSource dataSource,
                                   @Value("${faq.tenant.cache-ttl:60s}") Duration cacheTtl) {
        return new JdbcTenantRegistry(new JdbcTemplate(dataSource), cacheTtl);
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

    @Bean
    @ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
    public FilterRegistrationBean<Filter> adminAuthFilter(AdminProperties adminProperties,
                                                          TenantProperties tenantProperties,
                                                          ObjectMapper objectMapper,
                                                          ObjectProvider<TenantGuard> tenantGuard) {
        FilterRegistrationBean<Filter> registration = new FilterRegistrationBean<>();
        registration.setFilter(new AdminAuthFilter(adminProperties, tenantProperties,
                tenantGuard.getIfAvailable(), objectMapper));
        registration.addUrlPatterns("/api/*");
        registration.setName("adminAuthFilter");
        registration.setOrder(5);
        return registration;
    }
}
