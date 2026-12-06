package com.faqplatform.billing.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.faqplatform.core.crypto.SecretCipher;
import com.faqplatform.core.exception.BizException;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/** 通道配置：密钥加密入库、读取掩码、运行时解密、停用后不可用。 */
class PaymentChannelConfigServiceTest {

    private JdbcTemplate jdbc;
    private PaymentChannelConfigService service;

    @BeforeEach
    void setUp() {
        DriverManagerDataSource ds = new DriverManagerDataSource(
                "jdbc:h2:mem:paycfg" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
        jdbc = new JdbcTemplate(ds);
        jdbc.execute("CREATE TABLE payment_channel_config (id BIGINT AUTO_INCREMENT PRIMARY KEY, channel VARCHAR(16), "
                + "env VARCHAR(16), merchant_id VARCHAR(64), app_id VARCHAR(64), notify_url VARCHAR(255), "
                + "gateway_url VARCHAR(255), api_key_enc VARCHAR(512), cert_path VARCHAR(255), serial_no VARCHAR(64), "
                + "private_key_path VARCHAR(255), platform_cert_path VARCHAR(255), enabled TINYINT DEFAULT 0, "
                + "remark VARCHAR(255), created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP, "
                + "updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP, created_by BIGINT, updated_by BIGINT, "
                + "deleted TINYINT DEFAULT 0, UNIQUE (channel, env))");
        SecretCipher cipher = SecretCipher.fromHex("ab".repeat(32)).orElseThrow();
        service = new PaymentChannelConfigService(jdbc, cipher, "SANDBOX");
    }

    @Test
    void savesEncryptedKeyAndNeverReturnsIt() {
        PaymentChannelConfigService.ChannelView view = service.save(command("APIV3-SECRET", true), 9L);

        assertThat(view.apiKeyMasked()).isEqualTo("******");
        String stored = jdbc.queryForObject(
                "SELECT api_key_enc FROM payment_channel_config WHERE channel = 'WECHAT'", String.class);
        assertThat(stored).startsWith(SecretCipher.PREFIX).doesNotContain("APIV3-SECRET");
        assertThat(service.resolve("WECHAT", "SANDBOX").orElseThrow().apiKey()).isEqualTo("APIV3-SECRET");
    }

    @Test
    void blankKeyKeepsExistingCipher() {
        service.save(command("APIV3-SECRET", true), 9L);
        String before = jdbc.queryForObject("SELECT api_key_enc FROM payment_channel_config", String.class);

        service.save(command("", true), 9L);

        assertThat(jdbc.queryForObject("SELECT api_key_enc FROM payment_channel_config", String.class))
                .isEqualTo(before);
        assertThat(service.resolve("WECHAT", "SANDBOX").orElseThrow().apiKey()).isEqualTo("APIV3-SECRET");
    }

    @Test
    void disabledConfigIsNotResolvable() {
        service.save(command("APIV3-SECRET", false), 9L);

        assertThat(service.resolve("WECHAT", null)).isEmpty();
    }

    @Test
    void refusesKeyWithoutMasterKey() {
        PaymentChannelConfigService noCipher = new PaymentChannelConfigService(jdbc, null, "SANDBOX");

        assertThatThrownBy(() -> noCipher.save(command("APIV3-SECRET", true), 9L))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("主密钥");
    }

    @Test
    void keyPathsMustBeReadable() throws Exception {
        service.save(command("APIV3-SECRET", true), 9L);
        assertThat(service.resolve("WECHAT", null).orElseThrow().hasKeys()).isFalse();

        java.nio.file.Path key = java.nio.file.Files.createTempFile("mch", ".pem");
        java.nio.file.Path cert = java.nio.file.Files.createTempFile("platform", ".pem");
        key.toFile().deleteOnExit();
        cert.toFile().deleteOnExit();
        service.save(
                new PaymentChannelConfigService.SaveCommand(
                        "wechat",
                        "sandbox",
                        "1900000109",
                        "wx-app",
                        "https://console.example.com/pay/notify",
                        null,
                        "",
                        key.toString(),
                        "SERIAL-1",
                        key.toString(),
                        cert.toString(),
                        true,
                        null),
                9L);

        assertThat(service.resolve("WECHAT", null).orElseThrow().hasKeys()).isTrue();
    }

    private static PaymentChannelConfigService.SaveCommand command(String apiKey, boolean enabled) {
        return new PaymentChannelConfigService.SaveCommand(
                "wechat",
                "sandbox",
                "1900000109",
                "wx-app",
                "https://console.example.com/api/v1/pay/notify/WECHAT",
                "https://api.mch.weixin.qq.com",
                apiKey,
                "/certs/merchant.pem",
                "SERIAL-1",
                "/certs/private.pem",
                "/certs/platform.pem",
                enabled,
                "沙箱商户");
    }
}
