package com.faqplatform.account.config;

import com.faqplatform.account.crypto.PasswordHasher;
import com.faqplatform.account.crypto.PhoneCodec;
import com.faqplatform.account.service.ChannelSmsSender;
import com.faqplatform.account.service.LoginRateLimitStore;
import com.faqplatform.account.service.LoginRateLimiter;
import com.faqplatform.account.service.RedisLoginRateLimiter;
import com.faqplatform.account.service.SessionService;
import com.faqplatform.account.service.SmsChannelService;
import com.faqplatform.account.service.SmsCodeService;
import com.faqplatform.account.service.UserAccountService;
import com.faqplatform.account.web.ConsoleAuthFilter;
import com.faqplatform.core.crypto.SecretCipher;
import com.faqplatform.core.spi.SmsSender;
import com.faqplatform.core.tenant.TenantGuard;
import com.faqplatform.core.web.ClientIpResolver;
import com.faqplatform.openapi.config.OpenApiAutoConfiguration;
import com.faqplatform.tenant.config.TenantAutoConfiguration;
import com.faqplatform.tenant.service.TenantAdminService;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.Filter;
import java.net.URI;
import javax.sql.DataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.NoSuchBeanDefinitionException;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.autoconfigure.data.redis.RedisAutoConfiguration;
import org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 门户账号自动装配。
 *
 * <p>依赖租户模块的 {@link TenantAdminService}：注册要在同一个事务里开通租户，
 * 复用平台端已有的开通逻辑（配额校验、雪花 ID、缓存失效），不另写一份 INSERT。</p>
 *
 * <p>没有数据源时整块不装配：Lite 形态只跑开放接口，不需要账号体系。</p>
 */
@AutoConfiguration(
        after = {
            DataSourceAutoConfiguration.class,
            RedisAutoConfiguration.class,
            TenantAutoConfiguration.class,
            OpenApiAutoConfiguration.class
        })
@ConditionalOnProperty(prefix = "faq.console", name = "enabled", havingValue = "true", matchIfMissing = true)
@EnableConfigurationProperties({ConsoleProperties.class, SmsProperties.class})
public class AccountAutoConfiguration {

    private static final Logger log = LoggerFactory.getLogger(AccountAutoConfiguration.class);

    @Bean
    @ConditionalOnMissingBean
    public PasswordHasher passwordHasher() {
        return new PasswordHasher();
    }

    /**
     * 短信通道按开关装配：mock 只打日志，真实模式优先走后台配置的多通道池。
     *
     * <p>mock 不打外部请求，手机号掩码，验证码默认写日志便于联调取码；生产 profile 下直接拒绝 mock，
     * 避免漏配后把验证码写进日志或让用户收不到短信。</p>
     *
     * <p>真实模式先读 {@code sms_channel} 表（按优先级 failover、按免费额度自动切换）；
     * 通道表为空时回落到单个 {@code faq.console.sms.url} 网关，老配置不需要改。</p>
     */
    @Bean
    @ConditionalOnMissingBean(SmsSender.class)
    public SmsSender smsSender(
            SmsProperties sms,
            Environment environment,
            ObjectProvider<SmsChannelService> channelService,
            PhoneCodec phoneCodec) {
        return wireSmsSender(sms, environment.acceptsProfiles(Profiles.of("prod")), channelService, phoneCodec);
    }

    /** 测试入口：显式指定是否按生产 profile 处理。 */
    SmsSender smsSender(SmsProperties sms, boolean prod) {
        return wireSmsSender(sms, prod, null, null);
    }

    private SmsSender wireSmsSender(
            SmsProperties sms,
            boolean prod,
            ObjectProvider<SmsChannelService> channelService,
            PhoneCodec phoneCodec) {
        if (sms.mockEnabled()) {
            if (prod) {
                throw new IllegalStateException("生产环境禁止开启 faq.console.sms.mock-enabled；请配置真实网关并设为 false");
            }
            log.warn("短信处于 mock 模式：手机号掩码、验证码默认写入日志；生产必须设置 " + "faq.console.sms.mock-enabled=false");
            return new LoggingSmsSender(sms.logCode());
        }
        SmsSender legacy = legacySender(sms);
        SmsChannelService channels = channelService == null ? null : channelService.getIfAvailable();
        if (channels == null || phoneCodec == null) {
            if (legacy == null) {
                throw new IllegalStateException(
                        "真实短信模式但没有可用通道：请在管理台配置短信通道，或设置 faq.console.sms.url 兼容单网关");
            }
            return legacy;
        }
        return new ChannelSmsSender(channels, phoneCodec, sms.timeout(), legacy);
    }

    /** 单网关兼容通道；未配置 url 时返回 null，由多通道池独占发送。 */
    private SmsSender legacySender(SmsProperties sms) {
        if (sms.url() == null || sms.url().isBlank()) {
            return null;
        }
        URI uri;
        try {
            uri = URI.create(sms.url());
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException("faq.console.sms.url 不是合法地址：" + sms.url(), e);
        }
        if (uri.getHost() == null
                || (!"http".equalsIgnoreCase(uri.getScheme()) && !"https".equalsIgnoreCase(uri.getScheme()))) {
            throw new IllegalStateException("faq.console.sms.url 必须是 http/https 绝对地址：" + sms.url());
        }
        return new HttpSmsSender(sms);
    }

    /** 通道池：密钥与接入凭据共用主密钥 {@code faq.openapi.secret-key}；未配置时只能读列表、不能保存密钥。 */
    @Bean
    @ConditionalOnBean(DataSource.class)
    @ConditionalOnMissingBean
    public SmsChannelService smsChannelService(
            DataSource dataSource, @Value("${faq.openapi.secret-key:}") String secretKey) {
        SecretCipher cipher = SecretCipher.fromHex(secretKey).orElse(null);
        return new SmsChannelService(new JdbcTemplate(dataSource), cipher);
    }

    @Bean
    @ConditionalOnMissingBean
    public PhoneCodec phoneCodec(ConsoleProperties properties, Environment environment) {
        boolean prod = environment.acceptsProfiles(Profiles.of("prod"));
        if (prod
                && (properties.phonePepper() == null || properties.phonePepper().isBlank())) {
            throw new IllegalStateException("生产环境必须配置 faq.console.phone-pepper，拒绝使用开发默认 pepper");
        }
        if (prod && (properties.secretKey() == null || properties.secretKey().isBlank())) {
            throw new IllegalStateException("生产环境必须配置 faq.console.secret-key，手机号密文不能降级为仅掩码");
        }
        SecretCipher cipher = SecretCipher.fromHex(properties.secretKey()).orElse(null);
        return new PhoneCodec(properties.phonePepper(), cipher);
    }

    @Bean
    @ConditionalOnBean(DataSource.class)
    @ConditionalOnMissingBean
    public SmsCodeService smsCodeService(
            DataSource dataSource, ConsoleProperties properties, SmsSender smsSender, PhoneCodec phoneCodec) {
        return new SmsCodeService(new JdbcTemplate(dataSource), properties, smsSender, phoneCodec);
    }

    @Bean
    @ConditionalOnBean(DataSource.class)
    @ConditionalOnMissingBean
    public SessionService sessionService(DataSource dataSource, ConsoleProperties properties) {
        return new SessionService(new JdbcTemplate(dataSource), properties);
    }

    /** 只有请求来自可信代理时才读取 X-Forwarded-For，默认不信任任何代理。 */
    @Bean
    @ConditionalOnMissingBean
    public ClientIpResolver clientIpResolver(@Value("${faq.console.trusted-proxies:}") String trustedProxies) {
        return new ClientIpResolver(trustedProxies);
    }

    /**
     * 登录按 IP 每分钟限流，默认 10 次。单实例用内存；prod 或 cluster 强制 Redis，
     * 防止每台实例各算一份导致限流被放大。
     */
    @Bean
    @ConditionalOnMissingBean
    public LoginRateLimitStore loginRateLimitStore(
            @Value("${faq.console.login-per-ip-per-minute:10}") int limit,
            @Value("${faq.console.login-rate-limit-store:memory}") String store,
            Environment environment,
            ApplicationContext context) {
        String normalized = store == null ? "" : store.trim().toLowerCase(java.util.Locale.ROOT);
        boolean prod = environment.acceptsProfiles(Profiles.of("prod"));
        boolean cluster = environment.getProperty("faq.cluster.enabled", Boolean.class, false);
        if ((prod || cluster) && !"redis".equals(normalized)) {
            throw new IllegalStateException(
                    "生产或多实例环境必须设置 faq.console.login-rate-limit-store=redis，" + "否则登录限流在每个实例各算一份");
        }
        if ("redis".equals(normalized)) {
            StringRedisTemplate redis = lookupRedis(context);
            if (redis == null) {
                throw new IllegalStateException("faq.console.login-rate-limit-store=redis，但容器中没有 StringRedisTemplate："
                        + "请引入 spring-boot-starter-data-redis 并配置 spring.data.redis");
            }
            return new RedisLoginRateLimiter(redis, limit);
        }
        if (!"memory".equals(normalized)) {
            throw new IllegalStateException("faq.console.login-rate-limit-store 只能是 memory 或 redis，当前值：" + store);
        }
        return new LoginRateLimiter(limit);
    }

    private StringRedisTemplate lookupRedis(ApplicationContext context) {
        try {
            Class<?> type = Class.forName("org.springframework.data.redis.core.StringRedisTemplate");
            return (StringRedisTemplate) context.getBean(type);
        } catch (ClassNotFoundException | NoSuchBeanDefinitionException ex) {
            return null;
        }
    }

    @Bean
    @ConditionalOnBean(TenantAdminService.class)
    @ConditionalOnMissingBean
    public UserAccountService userAccountService(
            DataSource dataSource,
            TenantAdminService tenantAdminService,
            ConsoleProperties properties,
            PasswordHasher passwordHasher,
            PhoneCodec phoneCodec,
            SmsCodeService smsCodeService,
            SessionService sessionService,
            ObjectProvider<PlatformTransactionManager> transactionManager) {
        PlatformTransactionManager manager = transactionManager.getIfAvailable();
        TransactionTemplate template = manager == null ? null : new TransactionTemplate(manager);
        return new UserAccountService(
                new JdbcTemplate(dataSource),
                tenantAdminService,
                properties,
                passwordHasher,
                phoneCodec,
                smsCodeService,
                sessionService,
                template);
    }

    @Bean
    @ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
    @ConditionalOnBean(SessionService.class)
    public FilterRegistrationBean<Filter> consoleAuthFilter(
            ConsoleProperties properties,
            SessionService sessionService,
            ObjectProvider<TenantGuard> tenantGuard,
            ObjectMapper objectMapper) {
        FilterRegistrationBean<Filter> registration = new FilterRegistrationBean<>();
        registration.setFilter(
                new ConsoleAuthFilter(properties, sessionService, tenantGuard.getIfAvailable(), objectMapper));
        registration.addUrlPatterns("/api/v1/console/*");
        registration.setName("consoleAuthFilter");
        // 晚于 AdminAuthFilter(5)：它已放行 /api/v1/console/**，这里再做会话校验
        registration.setOrder(6);
        return registration;
    }
}
