package com.faqplatform.openapi.config;

import com.faqplatform.core.crypto.SecretCipher;
import com.faqplatform.core.tenant.TenantGuard;
import com.faqplatform.core.web.ClientIpResolver;
import com.faqplatform.openapi.service.AppCredentialService;
import com.faqplatform.openapi.support.AppCredentialResolver;
import com.faqplatform.openapi.support.AppCredentialStore;
import com.faqplatform.openapi.support.IdempotencyStore;
import com.faqplatform.openapi.support.InMemoryIdempotencyStore;
import com.faqplatform.openapi.support.InMemoryNonceStore;
import com.faqplatform.openapi.support.InMemoryTenantRateLimiter;
import com.faqplatform.openapi.support.NonceStore;
import com.faqplatform.openapi.support.RedisIdempotencyStore;
import com.faqplatform.openapi.support.RedisNonceStore;
import com.faqplatform.openapi.support.RedisTenantRateLimiter;
import com.faqplatform.openapi.support.ResolvedAppCredential;
import com.faqplatform.openapi.support.TenantRateLimiter;
import com.faqplatform.openapi.web.OpenApiCorsFilter;
import com.faqplatform.openapi.web.OpenApiIpPolicyFilter;
import com.faqplatform.openapi.web.OpenApiSignatureFilter;
import com.faqplatform.openapi.web.RateLimitFilter;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.servlet.Filter;
import java.time.Duration;
import javax.sql.DataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.NoSuchBeanDefinitionException;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.autoconfigure.data.redis.RedisAutoConfiguration;
import org.springframework.boot.autoconfigure.jackson.JacksonAutoConfiguration;
import org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 开放接口自动装配：签名过滤器 order=10，限流过滤器 order=15（均在租户过滤器之后）。
 * <p>防重放与限流默认进程内实现；多实例部署设置 {@code faq.openapi.store=redis} 切换为 Redis 共享实现。</p>
 * <p>凭据来源：有数据源且配置了 {@code faq.openapi.secret-key} 时「表优先、配置兜底」，
 * 否则退化为只读配置文件——本地开发与无库场景保持原有行为。</p>
 */
@AutoConfiguration(
        after = {JacksonAutoConfiguration.class, RedisAutoConfiguration.class, DataSourceAutoConfiguration.class})
@EnableConfigurationProperties({OpenApiProperties.class, OpenAiCompatProperties.class})
public class OpenApiAutoConfiguration {

    private static final Logger log = LoggerFactory.getLogger(OpenApiAutoConfiguration.class);

    private static final String DEMO_SECRET = "demo-secret-please-change";

    private static final int MIN_SECRET_LENGTH = 16;

    private static final java.util.concurrent.atomic.AtomicBoolean UNKNOWN_STORE_WARNED =
            new java.util.concurrent.atomic.AtomicBoolean();

    /**
     * 开放接口与账号模块共用同一套可信代理解析规则；账号模块已有同名 Bean 时自动让位。
     */
    @Bean
    @ConditionalOnMissingBean
    public ClientIpResolver openApiClientIpResolver(@Value("${faq.console.trusted-proxies:}") String trustedProxies) {
        return new ClientIpResolver(trustedProxies);
    }

    /**
     * 防重放存储：按 {@code faq.openapi.store} 选择实现。
     * <p>取值容错规则：明确写 redis 但容器里没有 StringRedisTemplate 时必须启动失败——
     * 静默退回进程内实现会让多实例下的防重放失效；其它任何取值（含大小写不符、拼写错误）
     * 一律按 memory 处理并告警，避免一个错别字把服务卡在启动阶段。</p>
     */
    @Bean
    @ConditionalOnMissingBean
    public NonceStore nonceStore(OpenApiProperties properties, ApplicationContext context) {
        if (properties.redisStore()) {
            StringRedisTemplate redisTemplate = lookupRedis(context);
            if (redisTemplate == null) {
                throw new IllegalStateException("faq.openapi.store=redis，但容器中没有 StringRedisTemplate："
                        + "请引入 spring-boot-starter-data-redis 并配置 spring.data.redis，或改回 memory");
            }
            log.info("开放接口防重放使用 Redis 共享存储");
            return new RedisNonceStore(redisTemplate);
        }
        if (!properties.memoryStore() && UNKNOWN_STORE_WARNED.compareAndSet(false, true)) {
            log.warn("未识别的 faq.openapi.store={}，已按 memory 处理；多实例部署请设为 redis", properties.store());
        }
        return new InMemoryNonceStore();
    }

    @Bean
    @ConditionalOnMissingBean
    public TenantRateLimiter tenantRateLimiter(OpenApiProperties properties, ApplicationContext context) {
        if (properties.redisStore()) {
            StringRedisTemplate redisTemplate = lookupRedis(context);
            if (redisTemplate == null) {
                throw new IllegalStateException("faq.openapi.store=redis，但容器中没有 StringRedisTemplate："
                        + "请引入 spring-boot-starter-data-redis 并配置 spring.data.redis，或改回 memory");
            }
            log.info("开放接口限流使用 Redis 共享计数");
            return new RedisTenantRateLimiter(redisTemplate);
        }
        return new InMemoryTenantRateLimiter();
    }

    /**
     * 幂等存储：与防重放/限流同一套 memory / redis 选择规则。
     * <p>幂等是"少算一次"的收益，不是安全边界，因此取值写错时按 memory 告警降级，
     * 不像 {@code store=redis} 那样直接让启动失败。</p>
     */
    @Bean
    @ConditionalOnMissingBean
    public IdempotencyStore idempotencyStore(OpenApiProperties properties, ApplicationContext context) {
        if (properties.redisStore()) {
            StringRedisTemplate redisTemplate = lookupRedis(context);
            if (redisTemplate == null) {
                throw new IllegalStateException("faq.openapi.store=redis，但容器中没有 StringRedisTemplate："
                        + "请引入 spring-boot-starter-data-redis 并配置 spring.data.redis，或改回 memory");
            }
            log.info("开放接口幂等使用 Redis 共享存储");
            return new RedisIdempotencyStore(redisTemplate);
        }
        return new InMemoryIdempotencyStore();
    }

    /**
     * 用类名查找，避免在未引入 redis 的场景下让本类的常量池解析 StringRedisTemplate。
     */
    private StringRedisTemplate lookupRedis(ApplicationContext context) {
        try {
            Class<?> type = Class.forName("org.springframework.data.redis.core.StringRedisTemplate");
            Object bean = context.getBean(type);
            return (StringRedisTemplate) bean;
        } catch (ClassNotFoundException | NoSuchBeanDefinitionException ex) {
            return null;
        }
    }

    /**
     * 凭据存储：表优先、配置兜底。只有存在数据源时才装配；否则签名过滤器直接用配置文件凭据。
     */
    @Bean
    @ConditionalOnBean(DataSource.class)
    @ConditionalOnMissingBean
    public AppCredentialStore appCredentialStore(
            DataSource dataSource,
            OpenApiProperties properties,
            @Value("${faq.openapi.secret-key:}") String secretKey,
            @Value("${faq.openapi.secret-key-previous:}") String previousKey,
            @Value("${faq.openapi.credential-cache-ttl:60s}") Duration cacheTtl,
            ObjectProvider<SecretCipher> cipherProvider) {
        SecretCipher cipher = resolveCipher(secretKey, previousKey, cipherProvider);
        return new AppCredentialStore(new JdbcTemplate(dataSource), properties, cipher, cacheTtl.toMillis());
    }

    /**
     * 平台端凭据治理服务：只在有库时可用（凭据要落库，没有库就没得管）。
     */
    @Bean
    @ConditionalOnBean(DataSource.class)
    @ConditionalOnMissingBean
    public AppCredentialService appCredentialService(
            DataSource dataSource,
            OpenApiProperties properties,
            AppCredentialStore store,
            ObjectProvider<TenantGuard> tenantGuard,
            ApplicationEventPublisher eventPublisher,
            @Value("${faq.openapi.secret-key:}") String secretKey,
            @Value("${faq.openapi.secret-key-previous:}") String previousKey,
            ObjectProvider<SecretCipher> cipherProvider) {
        return new AppCredentialService(
                new JdbcTemplate(dataSource),
                properties,
                resolveCipher(secretKey, previousKey, cipherProvider),
                tenantGuard.getIfAvailable(),
                store,
                eventPublisher);
    }

    /**
     * 主密钥解析：显式配置优先；未配置时回落到核心模块提供的 {@link SecretCipher}（本地开发密钥文件）。
     * 两者都没有才返回 null（表内密文一律不可用，但仍可用配置凭据）；
     * 配置了但格式不对直接抛异常——把"密钥写错"暴露在启动阶段，而不是等到第一个接入方验签失败。
     * 配了 {@code secret-key-previous} 时链上旧密钥，只用于解密旧密文（轮换灰度期）。
     */
    private SecretCipher resolveCipher(
            String secretKey, String previousKey, ObjectProvider<SecretCipher> cipherProvider) {
        try {
            SecretCipher cipher = SecretCipher.fromHex(secretKey).orElse(null);
            if (cipher == null) {
                // 本地开发：核心模块会从 ~/.faq-platform/dev-secret.key 生成或复用主密钥，
                // 这里复用同一个 Bean，避免门户签发凭据时报「主密钥缺失」。
                cipher = cipherProvider.getIfAvailable();
            }
            if (cipher == null) {
                log.warn("未配置 faq.openapi.secret-key（FAQ_APP_SECRET_KEY），" + "平台端无法签发/轮换凭据，tenant_app 中的密文凭据不可用");
                return null;
            }
            SecretCipher previous = SecretCipher.fromHex(previousKey).orElse(null);
            if (previous != null) {
                SecretCipher chained = cipher.withPrevious(previous);
                if (chained.hasPrevious()) {
                    log.info("已启用上一把主密钥（灰度解密）：新写入用当前密钥，旧密文回落旧密钥解");
                    cipher = chained;
                } else {
                    log.warn("faq.openapi.secret-key-previous 与 secret-key 相同，已忽略：没有可灰度的旧密文");
                }
            }
            return cipher;
        } catch (IllegalArgumentException ex) {
            throw new IllegalStateException(ex.getMessage(), ex);
        }
    }

    @Bean
    @ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
    public FilterRegistrationBean<Filter> openApiCorsFilter(OpenApiProperties properties) {
        FilterRegistrationBean<Filter> registration = new FilterRegistrationBean<>();
        registration.setFilter(new OpenApiCorsFilter(properties));
        registration.addUrlPatterns("/openapi/*");
        registration.setName("openApiCorsFilter");
        registration.setOrder(5);
        return registration;
    }

    @Bean
    @ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
    public FilterRegistrationBean<Filter> openApiSignatureFilter(
            OpenApiProperties properties,
            ObjectProvider<AppCredentialResolver> resolverProvider,
            NonceStore nonceStore,
            ObjectProvider<TenantGuard> tenantGuard,
            ObjectMapper objectMapper) {
        warnWeakSecrets(properties);
        // 无数据源时，凭据只从配置文件读取
        AppCredentialResolver resolver = resolverProvider.getIfAvailable(
                () -> appId -> properties.find(appId).map(ResolvedAppCredential::fromConfig));
        FilterRegistrationBean<Filter> registration = new FilterRegistrationBean<>();
        registration.setFilter(new OpenApiSignatureFilter(
                properties, resolver, nonceStore, tenantGuard.getIfAvailable(), objectMapper));
        registration.addUrlPatterns("/openapi/*");
        registration.setName("openApiSignatureFilter");
        registration.setOrder(10);
        return registration;
    }

    @Bean
    @ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
    public FilterRegistrationBean<Filter> rateLimitFilter(
            OpenApiProperties properties,
            TenantRateLimiter rateLimiter,
            ObjectProvider<TenantGuard> tenantGuard,
            ObjectProvider<AppCredentialResolver> resolverProvider,
            ObjectMapper objectMapper) {
        FilterRegistrationBean<Filter> registration = new FilterRegistrationBean<>();
        // 无数据源时限流按租户配额计算，租户未配置时用默认配额
        registration.setFilter(new RateLimitFilter(
                properties,
                rateLimiter,
                tenantGuard.getIfAvailable(),
                objectMapper,
                resolverProvider.getIfAvailable(
                        () -> appId -> properties.find(appId).map(ResolvedAppCredential::fromConfig))));
        registration.addUrlPatterns("/openapi/*");
        registration.setName("rateLimitFilter");
        registration.setOrder(15);
        return registration;
    }

    @Bean
    @ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
    public FilterRegistrationBean<Filter> openApiIpPolicyFilter(
            OpenApiProperties properties,
            ObjectProvider<AppCredentialResolver> resolverProvider,
            ClientIpResolver clientIpResolver,
            ObjectMapper objectMapper,
            ObjectProvider<MeterRegistry> meterRegistry) {
        AppCredentialResolver resolver = resolverProvider.getIfAvailable(
                () -> appId -> properties.find(appId).map(ResolvedAppCredential::fromConfig));
        FilterRegistrationBean<Filter> registration = new FilterRegistrationBean<>();
        registration.setFilter(
                new OpenApiIpPolicyFilter(resolver, clientIpResolver, objectMapper, meterRegistry.getIfAvailable()));
        registration.addUrlPatterns("/openapi/*");
        registration.setName("openApiIpPolicyFilter");
        registration.setOrder(18);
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
                log.warn("接入应用 {} 使用默认或过短的签名密钥（长度 {}），生产环境必须通过环境变量覆盖", app.appId(), secret.length());
            }
        }
    }
}
