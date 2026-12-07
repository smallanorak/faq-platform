package com.faqplatform.config;

import com.faqplatform.account.config.ConsoleProperties;
import com.faqplatform.account.config.SmsProperties;
import com.faqplatform.billing.config.BillingProperties;
import com.faqplatform.openapi.config.OpenApiProperties;
import com.faqplatform.tenant.web.AdminProperties;
import com.faqplatform.tenant.web.PlatformProperties;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

/**
 * 启动期安全基线：生产 profile 下拒绝使用仓库里公开的默认凭据。
 * <p>为什么要在启动时失败：默认令牌/密钥写在 application.yml 里，一旦带着它上线，
 * 任何读过仓库的人都能直接调管理端和开放接口。启动失败比"静默带着弱凭据跑"安全得多。</p>
 * <p>本地开发（无 prod profile）不受影响，只打印提示。</p>
 */
@Component
public class SecurityBaselineCheck implements InitializingBean {

    private static final Logger log = LoggerFactory.getLogger(SecurityBaselineCheck.class);

    /** 仓库里出现过的默认值，全部视为弱凭据。 */
    private static final Set<String> KNOWN_DEFAULTS =
            Set.of("local-admin-token", "local-platform-token", "demo-secret-please-change");

    private final Environment environment;
    private final AdminProperties adminProperties;
    private final PlatformProperties platformProperties;
    private final OpenApiProperties openApiProperties;
    private final ObjectProvider<ConsoleProperties> consoleProperties;
    private final ObjectProvider<SmsProperties> smsProperties;
    private final ObjectProvider<BillingProperties> billingProperties;

    public SecurityBaselineCheck(
            Environment environment,
            AdminProperties adminProperties,
            PlatformProperties platformProperties,
            OpenApiProperties openApiProperties,
            ObjectProvider<ConsoleProperties> consoleProperties,
            ObjectProvider<SmsProperties> smsProperties,
            ObjectProvider<BillingProperties> billingProperties) {
        this.environment = environment;
        this.adminProperties = adminProperties;
        this.platformProperties = platformProperties;
        this.openApiProperties = openApiProperties;
        this.consoleProperties = consoleProperties;
        this.smsProperties = smsProperties;
        this.billingProperties = billingProperties;
    }

    @Override
    public void afterPropertiesSet() {
        List<String> weak = new ArrayList<>();
        adminProperties.tokens().forEach(token -> {
            if (isWeak(token.token())) {
                weak.add("faq.admin.tokens[" + token.displayName() + "]");
            }
        });
        platformProperties.tokens().forEach(token -> {
            if (isWeak(token.token())) {
                weak.add("faq.platform.tokens[" + token.displayName() + "]");
            }
        });
        openApiProperties.apps().forEach(app -> {
            if (isWeak(app.appSecret())) {
                weak.add("faq.openapi.apps[" + app.appId() + "].app-secret");
            }
        });
        ConsoleProperties console = consoleProperties.getIfAvailable();
        SmsProperties sms = smsProperties.getIfAvailable();
        BillingProperties billing = billingProperties.getIfAvailable();
        if (console != null) {
            if (isWeak(console.phonePepper())
                    || "faq-console-dev-pepper".equals(console.phonePepper().trim())) {
                weak.add("faq.console.phone-pepper");
            }
            if (isWeak(console.secretKey())) {
                weak.add("faq.console.secret-key");
            }
            if (!console.cookieSecure()) {
                weak.add("faq.console.cookie-secure");
            }
        }
        if (sms != null) {
            if (sms.mockEnabled()) {
                weak.add("faq.console.sms.mock-enabled");
            }
            if (sms.logCode()) {
                weak.add("faq.console.sms.log-code");
            }
        }
        if (isWeak(environment.getProperty("faq.openapi.secret-key"))) {
            weak.add("faq.openapi.secret-key");
        }
        if (billing != null && billing.mockEnabled()) {
            weak.add("faq.billing.mock-enabled");
        }
        boolean cluster = environment.getProperty("faq.cluster.enabled", Boolean.class, false);
        if (cluster) {
            if (!"redis".equals(environment.getProperty("faq.openapi.store", "memory"))) {
                weak.add("faq.openapi.store=redis（cluster 模式必须）");
            }
            if (!"redis".equals(environment.getProperty("faq.console.login-rate-limit-store", "memory"))) {
                weak.add("faq.console.login-rate-limit-store=redis（cluster 模式必须）");
            }
        }
        if (isProduction()) {
            if (environment.getProperty("faq.admin-ui.enabled", Boolean.class, true)) {
                weak.add("faq.admin-ui.enabled=false");
            }
            if (!"redis".equals(environment.getProperty("faq.openapi.store", "memory"))) {
                weak.add("faq.openapi.store=redis");
            }
            if (!"redis".equals(environment.getProperty("faq.console.login-rate-limit-store", "memory"))) {
                weak.add("faq.console.login-rate-limit-store=redis");
            }
        }
        if (weak.isEmpty()) {
            return;
        }
        if (isProduction()) {
            throw new IllegalStateException("检测到默认凭据或不安全开关，拒绝在生产 profile 下启动：" + weak
                    + "；请用 FAQ_ADMIN_TOKEN / FAQ_PLATFORM_TOKEN / FAQ_DEMO_APP_SECRET / "
                    + "FAQ_CONSOLE_PHONE_PEPPER / FAQ_CONSOLE_SECRET_KEY / FAQ_APP_SECRET_KEY 覆盖，"
                    + "并关闭 mock、验证码日志与 insecure cookie，启用 Redis 共享状态");
        }
        log.warn("当前使用默认凭据或不安全开关（仅限本地开发）：{}；上线前必须覆盖", weak);
    }

    private boolean isWeak(String value) {
        if (!StringUtils.hasText(value)) {
            return true;
        }
        String normalized = value.trim().toLowerCase(Locale.ROOT);
        return KNOWN_DEFAULTS.contains(normalized)
                || normalized.length() < 24
                || normalized.contains("change-me")
                || normalized.contains("changeme")
                || normalized.contains("please-change")
                || normalized.startsWith("local-")
                || normalized.startsWith("demo-");
    }

    private boolean isProduction() {
        for (String profile : environment.getActiveProfiles()) {
            String normalized = profile.toLowerCase(Locale.ROOT);
            if ("prod".equals(normalized) || "production".equals(normalized)) {
                return true;
            }
        }
        return false;
    }
}
