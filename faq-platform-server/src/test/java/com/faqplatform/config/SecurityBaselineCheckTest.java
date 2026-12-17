package com.faqplatform.config;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.faqplatform.account.config.ConsoleProperties;
import com.faqplatform.account.config.SmsProperties;
import com.faqplatform.billing.config.BillingProperties;
import com.faqplatform.openapi.config.OpenApiProperties;
import com.faqplatform.tenant.web.AdminProperties;
import com.faqplatform.tenant.web.PlatformProperties;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.mock.env.MockEnvironment;

class SecurityBaselineCheckTest {

    @Test
    void prodAcceptsStrongConfiguration() {
        SecurityBaselineCheck check = check(environment("false"));

        assertThatCode(check::afterPropertiesSet).doesNotThrowAnyException();
    }

    @Test
    void prodRejectsAdminUiAndWeakSecret() {
        MockEnvironment environment = environment("true");
        environment.setProperty("faq.openapi.secret-key", "change-me");

        SecurityBaselineCheck check = check(environment);

        assertThatThrownBy(check::afterPropertiesSet)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("faq.admin-ui.enabled=false")
                .hasMessageContaining("faq.openapi.secret-key");
    }

    private static MockEnvironment environment(String adminUiEnabled) {
        MockEnvironment environment = new MockEnvironment();
        environment.setActiveProfiles("prod");
        environment.setProperty("faq.admin-ui.enabled", adminUiEnabled);
        environment.setProperty("faq.openapi.store", "redis");
        environment.setProperty("faq.console.login-rate-limit-store", "redis");
        environment.setProperty("faq.cluster.enabled", "false");
        environment.setProperty("faq.openapi.secret-key", "a".repeat(64));
        return environment;
    }

    private static SecurityBaselineCheck check(MockEnvironment environment) {
        AdminProperties admin = new AdminProperties(
                true,
                "X-Admin-Token",
                List.of(new AdminProperties.AdminToken("a".repeat(32), 1L, "TENANT_ADMIN", "it")),
                true);
        PlatformProperties platform = new PlatformProperties(
                "X-Platform-Token", List.of(new PlatformProperties.PlatformToken("p".repeat(32), "it")));
        OpenApiProperties openapi = new OpenApiProperties(
                List.of(),
                300,
                Duration.ofMinutes(5),
                20,
                "redis",
                "X-App-Id",
                "X-Timestamp",
                "X-Nonce",
                "X-Signature",
                List.of());
        ConsoleProperties console = new ConsoleProperties(
                true,
                "faq_console_session",
                "faq_console_csrf",
                Duration.ofDays(7),
                Duration.ofMinutes(10),
                Duration.ofMinutes(5),
                Duration.ofSeconds(60),
                5,
                8,
                5,
                Duration.ofMinutes(15),
                "p".repeat(32),
                "a".repeat(64),
                0,
                "FREE",
                "FREE",
                2,
                false,
                true);
        SmsProperties sms = new SmsProperties(
                false, "https://sms.example.com", "", "FAQ", "TPL", Duration.ofSeconds(3), false, "code", "0");
        BillingProperties billing = new BillingProperties(
                true,
                Duration.ofHours(2),
                "",
                false,
                "PROD",
                new BillingProperties.Manual("bank", "company", "account", "remark"));
        return new SecurityBaselineCheck(
                environment, admin, platform, openapi, provider(console), provider(sms), provider(billing));
    }

    private static <T> ObjectProvider<T> provider(T value) {
        @SuppressWarnings("unchecked")
        ObjectProvider<T> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(value);
        return provider;
    }
}
