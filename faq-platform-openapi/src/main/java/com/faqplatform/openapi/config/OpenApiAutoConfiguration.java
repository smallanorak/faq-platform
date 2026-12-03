package com.faqplatform.openapi.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.faqplatform.core.tenant.TenantGuard;
import com.faqplatform.openapi.support.InMemoryNonceStore;
import com.faqplatform.openapi.support.InMemoryTenantRateLimiter;
import com.faqplatform.openapi.support.NonceStore;
import com.faqplatform.openapi.support.RedisNonceStore;
import com.faqplatform.openapi.support.RedisTenantRateLimiter;
import com.faqplatform.openapi.support.TenantRateLimiter;
import com.faqplatform.openapi.web.OpenApiSignatureFilter;
import com.faqplatform.openapi.web.RateLimitFilter;
import jakarta.servlet.Filter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.autoconfigure.data.redis.RedisAutoConfiguration;
import org.springframework.boot.autoconfigure.jackson.JacksonAutoConfiguration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.data.redis.core.StringRedisTemplate;

/**
 * 开放接口自动装配：签名过滤器 order=10，限流过滤器 order=15（均在租户过滤器之后）。
 * <p>防重放与限流默认进程内实现；多实例部署设置 {@code faq.openapi.store=redis} 切换为 Redis 共享实现。</p>
 */
@AutoConfiguration(after = {JacksonAutoConfiguration.class, RedisAutoConfiguration.class})
@EnableConfigurationProperties(OpenApiProperties.class)
public class OpenApiAutoConfiguration {

    private static final Logger log = LoggerFactory.getLogger(OpenApiAutoConfiguration.class);

    private static final String DEMO_SECRET = "demo-secret-please-change";

    private static final int MIN_SECRET_LENGTH = 16;

    /**
     * 防重放存储：redis 模式下必须有 StringRedisTemplate，缺失直接启动失败——
     * 悄悄退回进程内实现在多实例下是安全漏洞，宁可起不来。
     */
    @Bean
    @ConditionalOnProperty(prefix = "faq.openapi", name = "store", havingValue = "redis")
    @ConditionalOnClass(StringRedisTemplate.class)
    public NonceStore redisNonceStore(StringRedisTemplate redisTemplate) {
        log.info("开放接口防重放使用 Redis 共享存储");
        return new RedisNonceStore(redisTemplate);
    }

    @Bean
    @ConditionalOnProperty(prefix = "faq.openapi", name = "store", havingValue = "redis")
    @ConditionalOnClass(StringRedisTemplate.class)
    public TenantRateLimiter redisTenantRateLimiter(StringRedisTemplate redisTemplate) {
        log.info("开放接口限流使用 Redis 共享计数");
        return new RedisTenantRateLimiter(redisTemplate);
    }

    @Bean
    @ConditionalOnProperty(prefix = "faq.openapi", name = "store", havingValue = "memory", matchIfMissing = true)
    @ConditionalOnMissingBean
    public NonceStore nonceStore() {
        return new InMemoryNonceStore();
    }

    @Bean
    @ConditionalOnProperty(prefix = "faq.openapi", name = "store", havingValue = "memory", matchIfMissing = true)
    @ConditionalOnMissingBean
    public TenantRateLimiter tenantRateLimiter() {
        return new InMemoryTenantRateLimiter();
    }

    @Bean
    @ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
    public FilterRegistrationBean<Filter> openApiSignatureFilter(OpenApiProperties properties,
                                                                 NonceStore nonceStore,
                                                                 ObjectProvider<TenantGuard> tenantGuard,
                                                                 ObjectMapper objectMapper) {
        warnWeakSecrets(properties);
        FilterRegistrationBean<Filter> registration = new FilterRegistrationBean<>();
        registration.setFilter(new OpenApiSignatureFilter(properties, nonceStore,
                tenantGuard.getIfAvailable(), objectMapper));
        registration.addUrlPatterns("/openapi/*");
        registration.setName("openApiSignatureFilter");
        registration.setOrder(10);
        return registration;
    }

    @Bean
    @ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
    public FilterRegistrationBean<Filter> rateLimitFilter(OpenApiProperties properties,
                                                          TenantRateLimiter rateLimiter,
                                                          ObjectProvider<TenantGuard> tenantGuard,
                                                          ObjectMapper objectMapper) {
        FilterRegistrationBean<Filter> registration = new FilterRegistrationBean<>();
        registration.setFilter(new RateLimitFilter(properties, rateLimiter,
                tenantGuard.getIfAvailable(), objectMapper));
        registration.addUrlPatterns("/openapi/*");
        registration.setName("rateLimitFilter");
        registration.setOrder(15);
        return registration;
    }

    /**
     * 启动即暴露弱密钥：空密钥与演示默认密钥在日志里刺眼可见，避免带着 demo 配置上生产。
     */
    private void warnWeakSecrets(OpenApiProperties properties) {
        for (OpenApiProperties.AppCredential app : properties.apps()) {
            String secret = app.appSecret();
            if (secret == null || secret.isBlank()) {
                log.warn("接入应用 {} 未配置签名密钥，该应用将无法调用开放接口", app.appId());
            } else if (DEMO_SECRET.equals(secret) || secret.length() < MIN_SECRET_LENGTH) {
                log.warn("接入应用 {} 使用默认或过短的签名密钥（长度 {}），生产环境必须通过环境变量覆盖",
                        app.appId(), secret.length());
            }
        }
    }
}
