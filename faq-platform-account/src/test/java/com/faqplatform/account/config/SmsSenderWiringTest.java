package com.faqplatform.account.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import org.junit.jupiter.api.Test;

/** 短信开关装配：mock 不外发，真实模式缺 url 快速失败。 */
class SmsSenderWiringTest {

    private final AccountAutoConfiguration configuration = new AccountAutoConfiguration();

    @Test
    void mockSwitchWiresLoggingSender() {
        assertThat(configuration.smsSender(properties(true, ""), false).name()).isEqualTo("logging");
    }

    @Test
    void productionProfileRejectsMockSender() {
        assertThatThrownBy(() -> configuration.smsSender(properties(true, ""), true))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("生产环境禁止");
    }

    @Test
    void realModeRequiresUrl() {
        assertThatThrownBy(() -> configuration.smsSender(properties(false, ""), false))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("faq.console.sms.url");
    }

    @Test
    void realModeRejectsMalformedUrl() {
        assertThatThrownBy(() -> configuration.smsSender(properties(false, "not a url"), false))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("不是合法地址");
    }

    @Test
    void realModeRejectsNonHttpScheme() {
        assertThatThrownBy(() -> configuration.smsSender(properties(false, "ftp://example.com/sms"), false))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("http/https");
    }

    @Test
    void realModeWiresHttpSender() {
        assertThat(configuration
                        .smsSender(properties(false, "http://127.0.0.1:9/sms"), false)
                        .name())
                .isEqualTo("http");
    }

    private static SmsProperties properties(boolean mock, String url) {
        return new SmsProperties(mock, url, "", "FAQ", "TPL-1", Duration.ofSeconds(2), false, "code", "0");
    }
}
