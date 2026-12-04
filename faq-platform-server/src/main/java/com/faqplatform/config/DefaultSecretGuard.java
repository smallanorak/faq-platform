package com.faqplatform.config;

import com.faqplatform.openapi.config.OpenApiProperties;
import com.faqplatform.tenant.web.AdminProperties;
import com.faqplatform.tenant.web.PlatformProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * 生产环境拒绝已知默认密钥。
 *
 * <p>为什么要在启动期拦而不是只在文档里提醒：默认密钥是"本地开箱即用"的必要妥协，
 * 而生产忘改是必然事件——文档没人读第二遍，异常会让部署当场失败，没人能忽略。</p>
 *
 * <p>只在 {@code prod} profile 生效，本地与测试环境照常启动（它们本来就用默认值）。</p>
 */
@Component
@Profile("prod")
public class DefaultSecretGuard implements InitializingBean {

    private static final Logger log = LoggerFactory.getLogger(DefaultSecretGuard.class);

    /** 仓库里出现过的默认值。新增默认值时记得同步这里。 */
    private static final Set<String> KNOWN_DEFAULTS = Set.of(
            "demo-secret-please-change",
            "local-admin-token",
            "local-platform-token");

    private final AdminProperties admin;
    private final PlatformProperties platform;
    private final OpenApiProperties openapi;

    public DefaultSecretGuard(AdminProperties admin, PlatformProperties platform, OpenApiProperties openapi) {
        this.admin = admin;
        this.platform = platform;
        this.openapi = openapi;
    }

    @Override
    public void afterPropertiesSet() {
        List<String> hits = new ArrayList<>();
        if (admin != null && admin.tokens() != null) {
            for (AdminProperties.AdminToken token : admin.tokens()) {
                check(hits, "faq.admin.tokens[" + token.name() + "].token", token.token());
            }
        }
        if (platform != null && platform.tokens() != null) {
            for (PlatformProperties.PlatformToken token : platform.tokens()) {
                check(hits, "faq.platform.tokens[" + token.name() + "].token", token.token());
            }
        }
        if (openapi != null && openapi.apps() != null) {
            for (OpenApiProperties.AppCredential app : openapi.apps()) {
                check(hits, "faq.openapi.apps[" + app.appId() + "].app-secret", app.appSecret());
            }
        }
        if (!hits.isEmpty()) {
            throw new IllegalStateException(
                    "生产环境检测到已知默认密钥，拒绝启动：" + String.join("、", hits)
                            + "。请用环境变量覆盖（FAQ_ADMIN_TOKEN / FAQ_PLATFORM_TOKEN / FAQ_DEMO_APP_SECRET）后重启。");
        }
        log.info("默认密钥校验通过：未发现仓库内置的默认凭据");
    }

    private void check(List<String> hits, String location, String value) {
        if (value != null && KNOWN_DEFAULTS.contains(value)) {
            hits.add(location);
        }
    }
}
