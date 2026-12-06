package com.faqplatform.account.config;

import com.faqplatform.account.crypto.PasswordHasher;
import com.faqplatform.account.crypto.PhoneCodec;
import com.faqplatform.account.service.LoginRateLimiter;
import com.faqplatform.account.service.SessionService;
import com.faqplatform.account.service.SmsCodeService;
import com.faqplatform.account.service.UserAccountService;
import com.faqplatform.account.web.ConsoleAuthFilter;
import com.faqplatform.core.crypto.SecretCipher;
import com.faqplatform.core.spi.SmsSender;
import com.faqplatform.core.tenant.TenantGuard;
import com.faqplatform.openapi.config.OpenApiAutoConfiguration;
import com.faqplatform.tenant.config.TenantAutoConfiguration;
import com.faqplatform.tenant.service.TenantAdminService;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.Filter;
import javax.sql.DataSource;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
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
        after = {DataSourceAutoConfiguration.class, TenantAutoConfiguration.class, OpenApiAutoConfiguration.class})
@ConditionalOnProperty(prefix = "faq.console", name = "enabled", havingValue = "true", matchIfMissing = true)
@EnableConfigurationProperties(ConsoleProperties.class)
public class AccountAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    public PasswordHasher passwordHasher() {
        return new PasswordHasher();
    }

    /** 缺省只打日志；接入真实通道时新增 SmsSender Bean 即可顶替。 */
    @Bean
    @ConditionalOnMissingBean(SmsSender.class)
    public SmsSender loggingSmsSender(ConsoleProperties properties) {
        return new LoggingSmsSender(properties.logSmsCode());
    }

    @Bean
    @ConditionalOnMissingBean
    public PhoneCodec phoneCodec(ConsoleProperties properties) {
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

    /** 登录按 IP 每分钟限流，默认 10 次；与账号级失败锁定叠加。 */
    @Bean
    @ConditionalOnMissingBean
    public LoginRateLimiter loginRateLimiter(@Value("${faq.console.login-per-ip-per-minute:10}") int limit) {
        return new LoginRateLimiter(limit);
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
