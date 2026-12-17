package com.faqplatform.tenant.config;

import com.faqplatform.core.tenant.TenantGuard;
import com.faqplatform.tenant.isolation.RowIsolationStrategy;
import com.faqplatform.tenant.isolation.TenantIsolationStrategy;
import com.faqplatform.tenant.registry.JdbcSystemPromptStore;
import com.faqplatform.tenant.registry.JdbcTenantRegistry;
import com.faqplatform.tenant.service.AdminTokenService;
import com.faqplatform.tenant.service.TenantAdminService;
import com.faqplatform.tenant.service.TenantModeGate;
import com.faqplatform.tenant.service.TenantModelConfigService;
import com.faqplatform.tenant.web.AdminAuthFilter;
import com.faqplatform.tenant.web.AdminLoginProperties;
import com.faqplatform.tenant.web.AdminProperties;
import com.faqplatform.tenant.web.AdminTokenStore;
import com.faqplatform.tenant.web.PlatformAuthFilter;
import com.faqplatform.tenant.web.PlatformProperties;
import com.faqplatform.tenant.web.TenantContextFilter;
import com.faqplatform.tenant.web.TenantProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.Filter;
import java.time.Duration;
import javax.sql.DataSource;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 租户模块自动装配：上下文过滤器、管理端/平台端鉴权过滤器、隔离策略与租户注册表。
 */
@AutoConfiguration(after = DataSourceAutoConfiguration.class)
@EnableConfigurationProperties({
    TenantProperties.class,
    AdminProperties.class,
    AdminLoginProperties.class,
    PlatformProperties.class
})
public class TenantAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    public TenantIsolationStrategy tenantIsolationStrategy() {
        return new RowIsolationStrategy();
    }

    /**
     * 租户守卫：直接从数据源建 JdbcTemplate，避免与业务模块的 JdbcTemplate 产生装配顺序耦合。
     * <p>缓存时长可配 {@code faq.tenant.cache-ttl}：多实例部署时它就是「停用租户」的生效延迟。</p>
     * <p>返回具体类型（而非 TenantGuard）是为了让平台端治理服务能拿到 {@code invalidate}。</p>
     */
    @Bean
    @ConditionalOnBean(DataSource.class)
    @ConditionalOnMissingBean(TenantGuard.class)
    public JdbcTenantRegistry tenantGuard(
            DataSource dataSource,
            @Value("${faq.tenant.cache-ttl:60s}") Duration cacheTtl,
            @Value("${faq.billing.grace-days:3}") int graceDays) {
        return new JdbcTenantRegistry(new JdbcTemplate(dataSource), cacheTtl, Duration.ofDays(Math.max(graceDays, 0)));
    }

    @Bean
    @ConditionalOnBean(DataSource.class)
    @ConditionalOnMissingBean
    public JdbcSystemPromptStore systemPromptStore(
            DataSource dataSource, @Value("${faq.tenant.cache-ttl:60s}") Duration cacheTtl) {
        return new JdbcSystemPromptStore(new JdbcTemplate(dataSource), cacheTtl);
    }

    /**
     * 接入模式闸门：Pipeline 问一次「这个租户能不能生成」。
     * 缓存时长可配 {@code faq.tenant.mode-cache-ttl}，门户改模式会主动失效本机缓存。
     */
    @Bean
    @ConditionalOnBean(DataSource.class)
    @ConditionalOnMissingBean
    public TenantModeGate tenantModeGate(
            DataSource dataSource,
            @Value("${faq.tenant.mode-cache-ttl:30s}") Duration modeCacheTtl,
            ObjectProvider<com.faqplatform.core.tenant.QuotaGate> quotaGate,
            ObjectProvider<com.faqplatform.core.spi.TenantLlmConfigStore> modelStore) {
        return new TenantModeGate(
                new JdbcTemplate(dataSource), modeCacheTtl, quotaGate.getIfAvailable(), modelStore.getIfAvailable());
    }

    /**
     * 租户模型配置：Key 加密依赖主密钥 Bean，未配置时仍注册服务（查询可用、保存 Key 报错），
     * 避免开发环境不配密钥就起不来。
     */
    @Bean
    @ConditionalOnBean(DataSource.class)
    @ConditionalOnMissingBean
    public TenantModelConfigService tenantModelConfigService(
            DataSource dataSource,
            ObjectProvider<com.faqplatform.core.crypto.SecretCipher> cipher,
            ApplicationEventPublisher events,
            @Value("${faq.tenant.model-cache-ttl:60s}") Duration modelCacheTtl,
            @Value("${faq.tenant.model-probe-timeout:8s}") Duration probeTimeout,
            @Value("${faq.plugin.llm.openai.enabled:false}") boolean platformLlmEnabled,
            @Value("${faq.plugin.llm.openai.base-url:https://api.openai.com/v1}") String platformLlmBaseUrl,
            @Value("${faq.plugin.llm.openai.api-key:}") String platformLlmApiKey,
            @Value("${faq.plugin.llm.openai.model:gpt-4o-mini}") String platformLlmModel,
            @Value("${faq.pipeline.steps.generate:false}") boolean platformGenerateStep,
            @Value("${faq.platform-model.stable.base-url:}") String stableBaseUrl,
            @Value("${faq.platform-model.stable.api-key:}") String stableApiKey,
            @Value("${faq.platform-model.stable.model:}") String stableModel,
            @Value("${faq.platform-model.stable.enabled:false}") boolean stableEnabled) {
        // 稳定档没单独配置时沿用保底档的地址与密钥，只换模型名；完全没配则不开放该档
        String stableResolvedBaseUrl =
                stableBaseUrl == null || stableBaseUrl.isBlank() ? platformLlmBaseUrl : stableBaseUrl;
        String stableResolvedApiKey = stableApiKey == null || stableApiKey.isBlank() ? platformLlmApiKey : stableApiKey;
        String stableResolvedModel = stableModel == null || stableModel.isBlank() ? platformLlmModel : stableModel;
        boolean stableResolvedEnabled = stableEnabled || platformLlmEnabled;
        return new TenantModelConfigService(
                new JdbcTemplate(dataSource),
                cipher.getIfAvailable(),
                events,
                modelCacheTtl,
                probeTimeout,
                new TenantModelConfigService.PlatformModel(
                        platformLlmBaseUrl,
                        platformLlmModel,
                        platformLlmApiKey,
                        platformLlmEnabled,
                        platformGenerateStep),
                new TenantModelConfigService.PlatformModel(
                        stableResolvedBaseUrl,
                        stableResolvedModel,
                        stableResolvedApiKey,
                        stableResolvedEnabled,
                        platformGenerateStep));
    }

    @Bean
    @ConditionalOnBean(DataSource.class)
    @ConditionalOnMissingBean
    public TenantAdminService tenantAdminService(
            DataSource dataSource,
            ObjectProvider<JdbcTenantRegistry> registry,
            ObjectProvider<TenantModeGate> modeGate) {
        return new TenantAdminService(
                new JdbcTemplate(dataSource), registry.getIfAvailable(), modeGate.getIfAvailable());
    }

    /**
     * 管理端令牌的表化来源：表可用时以表为准，表不可用回落 yml（见 AdminTokenStore 注释）。
     * 启动完成后自动把配置里的令牌补进表，作为种子与「误删锁死」的恢复入口。
     */
    @Bean
    @ConditionalOnBean(DataSource.class)
    @ConditionalOnMissingBean
    public AdminTokenStore adminTokenStore(
            DataSource dataSource,
            AdminProperties adminProperties,
            @Value("${faq.admin.token-cache-ttl:60s}") Duration cacheTtl) {
        return new AdminTokenStore(new JdbcTemplate(dataSource), adminProperties, cacheTtl);
    }

    @Bean
    @ConditionalOnBean(AdminTokenStore.class)
    @ConditionalOnMissingBean
    public AdminTokenService adminTokenService(
            DataSource dataSource,
            AdminTokenStore store,
            ObjectProvider<TenantGuard> tenantGuard,
            ApplicationEventPublisher eventPublisher) {
        return new AdminTokenService(new JdbcTemplate(dataSource), store, tenantGuard.getIfAvailable(), eventPublisher);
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
    public FilterRegistrationBean<Filter> platformAuthFilter(
            PlatformProperties platformProperties, ObjectMapper objectMapper) {
        FilterRegistrationBean<Filter> registration = new FilterRegistrationBean<>();
        registration.setFilter(new PlatformAuthFilter(platformProperties, objectMapper));
        registration.addUrlPatterns("/api/v1/platform/*");
        registration.setName("platformAuthFilter");
        registration.setOrder(4);
        return registration;
    }

    @Bean
    @ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
    public FilterRegistrationBean<Filter> adminAuthFilter(
            AdminProperties adminProperties,
            TenantProperties tenantProperties,
            ObjectMapper objectMapper,
            ObjectProvider<TenantGuard> tenantGuard,
            ObjectProvider<AdminTokenStore> tokenStore) {
        FilterRegistrationBean<Filter> registration = new FilterRegistrationBean<>();
        AdminTokenStore store = tokenStore.getIfAvailable();
        // 没有数据源时退回「只认配置文件」的形态，保证 Lite 单机也能跑
        AdminAuthFilter filter = store == null
                ? new AdminAuthFilter(adminProperties, tenantProperties, tenantGuard.getIfAvailable(), objectMapper)
                : new AdminAuthFilter(
                        adminProperties, store, tenantProperties, tenantGuard.getIfAvailable(), objectMapper);
        registration.setFilter(filter);
        registration.addUrlPatterns("/api/*");
        registration.setName("adminAuthFilter");
        registration.setOrder(5);
        return registration;
    }
}
