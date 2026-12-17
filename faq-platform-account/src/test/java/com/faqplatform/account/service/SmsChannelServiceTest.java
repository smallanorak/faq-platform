package com.faqplatform.account.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.faqplatform.core.crypto.SecretCipher;
import com.faqplatform.core.exception.BizException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabase;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseBuilder;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseType;

/**
 * 短信通道池：配置增改删、密钥加密、可用性筛选与熔断。
 *
 * <p>时间是注入的 Clock，熔断窗口不靠 sleep 验证。</p>
 */
class SmsChannelServiceTest {

    private EmbeddedDatabase db;
    private JdbcTemplate jdbc;
    private SecretCipher cipher;
    private SmsChannelService service;

    private static final Clock FIXED = Clock.fixed(Instant.parse("2026-12-17T02:00:00Z"), ZoneOffset.UTC);

    @BeforeEach
    void setUp() {
        db = new EmbeddedDatabaseBuilder()
                .setType(EmbeddedDatabaseType.H2)
                .generateUniqueName(true)
                .build();
        jdbc = new JdbcTemplate(db);
        jdbc.execute("CREATE TABLE sms_channel ("
                + "id BIGINT AUTO_INCREMENT PRIMARY KEY, name VARCHAR(64) NOT NULL, provider VARCHAR(32) NOT NULL, "
                + "endpoint VARCHAR(255), app_key VARCHAR(128), app_secret_enc VARCHAR(1024), "
                + "sign_name VARCHAR(64), template_code VARCHAR(64), template_body VARCHAR(255), "
                + "ext_json VARCHAR(1024), priority INT DEFAULT 100, enabled TINYINT DEFAULT 1, "
                + "daily_quota INT DEFAULT 0, used_today INT DEFAULT 0, used_date DATE, fail_count INT DEFAULT 0, "
                + "last_error_at TIMESTAMP, last_error VARCHAR(512), remark VARCHAR(255), "
                + "created_by BIGINT, updated_by BIGINT, deleted TINYINT DEFAULT 0)");
        jdbc.execute("CREATE TABLE sms_send_log ("
                + "id BIGINT AUTO_INCREMENT PRIMARY KEY, phone_hash CHAR(64) NOT NULL, scene VARCHAR(16) NOT NULL, "
                + "channel_id BIGINT, provider VARCHAR(32), success TINYINT DEFAULT 0, "
                + "response_code VARCHAR(64), error VARCHAR(512), ip VARCHAR(64))");
        cipher = SecretCipher.fromHex("11".repeat(32)).orElseThrow();
        service = new SmsChannelService(jdbc, cipher, FIXED);
    }

    @AfterEach
    void tearDown() {
        db.shutdown();
    }

    private SmsChannelService.SaveCommand command(String name, String provider) {
        return new SmsChannelService.SaveCommand(
                name,
                provider,
                "https://sms.example.com/send",
                "app-key",
                "app-secret",
                "FAQ 平台",
                "SMS_001",
                "验证码 {code}",
                null,
                10,
                true,
                0,
                null);
    }

    @Test
    @DisplayName("新建：密钥加密入库，列表只回是否已配置")
    void createEncryptsSecret() {
        var view = service.create(command("阿里云-主", "aliyun"), 1L);

        assertThat(view.provider()).isEqualTo("ALIYUN");
        assertThat(view.secretConfigured()).isTrue();
        String stored =
                jdbc.queryForObject("SELECT app_secret_enc FROM sms_channel WHERE id = ?", String.class, view.id());
        assertThat(stored).startsWith(SecretCipher.PREFIX);
        assertThat(cipher.decrypt(stored)).isEqualTo("app-secret");
    }

    @Test
    @DisplayName("更新：不传密钥沿用旧值，传了新密钥重新加密")
    void updateKeepsSecretWhenBlank() {
        var created = service.create(command("主通道", "GENERIC_HTTP"), 1L);
        String before =
                jdbc.queryForObject("SELECT app_secret_enc FROM sms_channel WHERE id = ?", String.class, created.id());

        var blank = new SmsChannelService.SaveCommand(
                "主通道改",
                "GENERIC_HTTP",
                "https://sms.example.com/send",
                "app-key",
                null,
                "FAQ 平台",
                "SMS_001",
                null,
                null,
                20,
                false,
                100,
                "备用");
        service.update(created.id(), blank, 2L);
        String kept =
                jdbc.queryForObject("SELECT app_secret_enc FROM sms_channel WHERE id = ?", String.class, created.id());
        assertThat(kept).isEqualTo(before);

        var rotated = new SmsChannelService.SaveCommand(
                "主通道改",
                "GENERIC_HTTP",
                "https://sms.example.com/send",
                "app-key",
                "new-secret",
                "FAQ 平台",
                "SMS_001",
                null,
                null,
                20,
                false,
                100,
                null);
        service.update(created.id(), rotated, 2L);
        String after =
                jdbc.queryForObject("SELECT app_secret_enc FROM sms_channel WHERE id = ?", String.class, created.id());
        assertThat(after).isNotEqualTo(before);
        assertThat(cipher.decrypt(after)).isEqualTo("new-secret");
    }

    @Test
    @DisplayName("更新与删除：通道不存在时报 NOT_FOUND，删除是软删")
    void updateAndDeleteMissingChannel() {
        assertThatThrownBy(() -> service.update(999L, command("不存在", "GENERIC_HTTP"), 1L))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("不存在");

        service.create(command("待删", "GENERIC_HTTP"), 1L);
        service.delete(1L, 1L);
        assertThat(service.list()).isEmpty();
        assertThat(jdbc.queryForObject("SELECT deleted FROM sms_channel WHERE id = 1", Integer.class))
                .isEqualTo(1);
    }

    @Test
    @DisplayName("校验：名字为空、协议非法、通用 HTTP 缺地址都拒绝")
    void validateRejectsBadInput() {
        assertThatThrownBy(() -> service.create(command("  ", "GENERIC_HTTP"), 1L))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("通道名");
        assertThatThrownBy(() -> service.create(command("x", "UNKNOWN"), 1L))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("provider");
        var noEndpoint = new SmsChannelService.SaveCommand(
                "x", "GENERIC_HTTP", "", null, null, null, null, null, null, 1, true, 0, null);
        assertThatThrownBy(() -> service.create(noEndpoint, 1L))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("网关地址");
    }

    @Test
    @DisplayName("挑选：停用、额度打满、熔断中的通道都跳过，剩下的按优先级")
    void pickableFiltersDisabledQuotaAndCircuit() {
        long disabled = service.create(command("停用", "GENERIC_HTTP"), 1L).id();
        jdbc.update("UPDATE sms_channel SET enabled = 0 WHERE id = ?", disabled);

        long exhausted = service.create(command("额度满", "GENERIC_HTTP"), 1L).id();
        jdbc.update(
                "UPDATE sms_channel SET daily_quota = 2, used_today = 2, used_date = CURRENT_DATE WHERE id = ?",
                exhausted);

        long tripped = service.create(command("熔断", "ALIYUN"), 1L).id();
        jdbc.update("UPDATE sms_channel SET fail_count = 5, last_error_at = ? WHERE id = ?", FIXED.instant(), tripped);

        long healthy = service.create(command("可用", "ALIYUN"), 1L).id();
        jdbc.update("UPDATE sms_channel SET priority = 1 WHERE id = ?", healthy);

        List<SmsChannelService.Channel> picked = service.pickable();
        assertThat(picked).extracting(SmsChannelService.Channel::id).containsExactly(healthy);
    }

    @Test
    @DisplayName("额度：跨天后重置，昨日用量不再计入")
    void quotaResetsNextDay() {
        long id = service.create(command("额度", "GENERIC_HTTP"), 1L).id();
        jdbc.update(
                "UPDATE sms_channel SET daily_quota = 1, used_today = 1, used_date = ? WHERE id = ?",
                java.sql.Date.valueOf("2026-12-16"),
                id);
        assertThat(service.pickable()).hasSize(1);
    }

    @Test
    @DisplayName("熔断：冷却 5 分钟后重新参与")
    void circuitClosesAfterCooldown() {
        long id = service.create(command("熔断恢复", "GENERIC_HTTP"), 1L).id();
        jdbc.update(
                "UPDATE sms_channel SET fail_count = 5, last_error_at = ? WHERE id = ?",
                java.sql.Timestamp.from(FIXED.instant().minus(Duration.ofMinutes(6))),
                id);
        assertThat(service.pickable()).extracting(SmsChannelService.Channel::id).containsExactly(id);
    }

    @Test
    @DisplayName("发送结果：成功清零失败并累加当日用量，失败累加计数与摘要")
    void recordSuccessAndFailure() {
        var created = service.create(command("计数", "GENERIC_HTTP"), 1L);
        var channel = service.pickable().get(0);

        service.recordFailure(channel, "超时" + "x".repeat(600));
        assertThat(jdbc.queryForObject("SELECT fail_count FROM sms_channel WHERE id = ?", Integer.class, created.id()))
                .isEqualTo(1);
        String error =
                jdbc.queryForObject("SELECT last_error FROM sms_channel WHERE id = ?", String.class, created.id());
        assertThat(error).hasSize(500);

        service.recordSuccess(channel);
        service.recordSuccess(channel);
        assertThat(jdbc.queryForObject("SELECT fail_count FROM sms_channel WHERE id = ?", Integer.class, created.id()))
                .isZero();
        assertThat(jdbc.queryForObject("SELECT used_today FROM sms_channel WHERE id = ?", Integer.class, created.id()))
                .isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT last_error FROM sms_channel WHERE id = ?", String.class, created.id()))
                .isNull();
    }

    @Test
    @DisplayName("流水：成功与失败都落表，通道为空时也能记")
    void writeLogRecordsBothOutcomes() {
        service.create(command("流水", "GENERIC_HTTP"), 1L);
        var picked = service.pickable().get(0);

        service.writeLog("hash-1", "REGISTER", picked, true, "200", null);
        service.writeLog("hash-2", "LOGIN", null, false, null, "通道未配置");

        assertThat(jdbc.queryForObject("SELECT COUNT(1) FROM sms_send_log", Integer.class))
                .isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT error FROM sms_send_log WHERE phone_hash = 'hash-2'", String.class))
                .isEqualTo("通道未配置");
    }

    @Test
    @DisplayName("解密：没有密文回 null，主密钥缺失时明确报错")
    void secretRequiresCipher() {
        var noCipher = new SmsChannelService(jdbc, null, FIXED);
        var channel = new SmsChannelService.Channel(
                1L,
                "x",
                "GENERIC_HTTP",
                "https://sms.example.com",
                "key",
                cipher.encrypt("s"),
                null,
                null,
                null,
                null,
                true,
                0,
                0,
                null,
                0,
                null);
        assertThatThrownBy(() -> noCipher.secret(channel))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("faq.openapi.secret-key");

        var empty = new SmsChannelService.Channel(
                1L,
                "x",
                "GENERIC_HTTP",
                "https://sms.example.com",
                "key",
                null,
                null,
                null,
                null,
                null,
                true,
                0,
                0,
                null,
                0,
                null);
        assertThat(service.secret(empty)).isNull();
        assertThat(service.secret(channel)).isEqualTo("s");
    }

    @Test
    @DisplayName("表不存在：挑选返回空列表而不是抛异常，保证升级期不阻断启动")
    void pickableToleratesMissingTable() {
        jdbc.execute("DROP TABLE sms_send_log");
        jdbc.execute("DROP TABLE sms_channel");
        assertThat(service.pickable()).isEmpty();
    }
}
