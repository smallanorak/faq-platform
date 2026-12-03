package com.faqplatform.config;

import com.faqplatform.openapi.config.OpenApiProperties;
import com.faqplatform.tenant.web.AdminProperties;
import com.faqplatform.tenant.web.PlatformProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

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
    private static final Set<String> KNOWN_DEFAULTS = Set.of(
            "local-admin-token",
            "local-platform-token",
            "demo-secret-please-change");

    private final Environment environment;
    private final AdminProperties adminProperties;
    private final PlatformProperties platformProperties;
    private final OpenApiProperties openApiProperties;

    public SecurityBaselineCheck(Environment environment, AdminProperties adminProperties,
                                 PlatformProperties platformProperties,
                                 OpenApiProperties openApiProperties) {
        this.environment = environment;
        this.adminProperties = adminProperties;
        this.platformProperties = platformProperties;
        this.openApiProperties = openApiProperties;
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
        if (weak.isEmpty()) {
            return;
        }
        if (isProduction()) {
            throw new IllegalStateException("检测到默认凭据，拒绝在生产 profile 下启动：" + weak
                    + "；请用 FAQ_ADMIN_TOKEN / FAQ_PLATFORM_TOKEN / FAQ_DEMO_APP_SECRET 覆盖");
        }
        log.warn("当前使用默认凭据（仅限本地开发）：{}；上线前必须通过环境变量覆盖", weak);
    }

    private boolean isWeak(String value) {
        return !StringUtils.hasText(value) || KNOWN_DEFAULTS.contains(value.trim());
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
