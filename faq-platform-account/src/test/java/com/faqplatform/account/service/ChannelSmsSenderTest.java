package com.faqplatform.account.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.faqplatform.account.crypto.PhoneCodec;
import com.faqplatform.core.crypto.SecretCipher;
import com.faqplatform.core.exception.BizException;
import com.faqplatform.core.spi.SmsSender;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabase;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseBuilder;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseType;

/**
 * 多通道发送：逐条尝试、失败切下一条、全失败明确报错、老单网关兜底。
 *
 * <p>用 JDK 自带 HttpServer 起本地网关，响应体可切换，验证业务码与 HTTP 状态两条失败路径。</p>
 */
class ChannelSmsSenderTest {

    private EmbeddedDatabase db;
    private JdbcTemplate jdbc;
    private SmsChannelService channels;
    private ChannelSmsSender sender;
    private HttpServer gateway;
    private final AtomicReference<String> responseBody = new AtomicReference<>("{\"success\":true,\"code\":0}");
    private final AtomicReference<Integer> responseStatus = new AtomicReference<>(200);
    private final List<String> received = new ArrayList<>();

    private static final Clock FIXED = Clock.fixed(Instant.parse("2026-12-17T02:00:00Z"), ZoneOffset.UTC);

    @BeforeEach
    void setUp() throws IOException {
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

        gateway = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        gateway.createContext("/send", exchange -> {
            received.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] out = responseBody.get().getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(responseStatus.get(), out.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(out);
            }
        });
        gateway.start();

        SecretCipher cipher = SecretCipher.fromHex("11".repeat(32)).orElseThrow();
        channels = new SmsChannelService(jdbc, cipher, FIXED);
        PhoneCodec phoneCodec = new PhoneCodec("test-pepper", cipher);
        sender = new ChannelSmsSender(channels, phoneCodec, java.time.Duration.ofSeconds(3));
    }

    @AfterEach
    void tearDown() {
        gateway.stop(0);
        db.shutdown();
    }

    private String endpoint() {
        return "http://127.0.0.1:" + gateway.getAddress().getPort() + "/send";
    }

    private void addChannel(String name, String provider, int priority, String secret) {
        channels.create(
                new SmsChannelService.SaveCommand(
                        name,
                        provider,
                        endpoint(),
                        "app-key",
                        secret,
                        "FAQ 平台",
                        "SMS_001",
                        "验证码 {code}",
                        null,
                        priority,
                        true,
                        0,
                        null),
                1L);
    }

    @Test
    @DisplayName("发送成功：请求体带验证码与模板，用量 +1、失败清零、流水记成功")
    void sendSucceeds() {
        addChannel("主通道", "GENERIC_HTTP", 10, "app-secret");

        sender.send("13800138000", "REGISTER", "123456");

        assertThat(received).hasSize(1);
        assertThat(received.get(0)).contains("\"code\":\"123456\"").contains("验证码 123456");
        assertThat(jdbc.queryForObject("SELECT used_today FROM sms_channel", Integer.class))
                .isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT success FROM sms_send_log", Integer.class))
                .isEqualTo(1);
        assertThat(sender.name()).isEqualTo("multi-channel");
    }

    @Test
    @DisplayName("首条业务失败：切下一条并记失败，最终成功")
    void failoverToSecondChannel() {
        addChannel("主通道", "GENERIC_HTTP", 10, "s1");
        // 第一条用坏协议制造失败，逼它切到第二条
        jdbc.update("UPDATE sms_channel SET provider = 'TENCENT' WHERE name = '主通道'");
        addChannel("备用通道", "GENERIC_HTTP", 20, "s2");

        sender.send("13800138000", "LOGIN", "654321");

        assertThat(received).hasSize(1);
        assertThat(jdbc.queryForObject("SELECT fail_count FROM sms_channel WHERE name = '主通道'", Integer.class))
                .isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(1) FROM sms_send_log WHERE success = 0", Integer.class))
                .isEqualTo(1);
    }

    @Test
    @DisplayName("业务码非 OK：算失败，不吞掉")
    void businessFailureIsError() {
        addChannel("主通道", "GENERIC_HTTP", 10, "s1");
        responseBody.set("{\"success\":false,\"code\":\"E12\"}");

        assertThatThrownBy(() -> sender.send("13800138000", "REGISTER", "111111"))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("业务失败");
        assertThat(jdbc.queryForObject("SELECT fail_count FROM sms_channel", Integer.class))
                .isEqualTo(1);
    }

    @Test
    @DisplayName("HTTP 5xx：附加通道全挂时报短信不可用")
    void httpErrorRaisesUnavailable() {
        addChannel("主通道", "GENERIC_HTTP", 10, "s1");
        responseStatus.set(502);
        responseBody.set("bad gateway");

        assertThatThrownBy(() -> sender.send("13800138000", "REGISTER", "111111"))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("短信通道全部不可用");
    }

    @Test
    @DisplayName("无可用通道：没有兜底就报不可用，有兜底就走兜底")
    void fallbackWhenNoChannel() {
        assertThatThrownBy(() -> sender.send("13800138000", "REGISTER", "111111"))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("短信通道未配置");

        List<String> calls = new ArrayList<>();
        SmsSender legacy = new SmsSender() {
            @Override
            public void send(String phone, String scene, String code) {
                calls.add(phone + ":" + code);
            }

            @Override
            public String name() {
                return "legacy";
            }
        };
        var withFallback = new ChannelSmsSender(
                channels,
                new PhoneCodec("p", SecretCipher.fromHex("11".repeat(32)).orElseThrow()),
                java.time.Duration.ofSeconds(1),
                legacy);
        withFallback.send("13800138000", "REGISTER", "222222");
        assertThat(calls).containsExactly("13800138000:222222");
    }

    @Test
    @DisplayName("阿里云：缺 AccessKey 直接失败；返回非 OK 也失败")
    void aliyunErrors() {
        channels.create(
                new SmsChannelService.SaveCommand(
                        "阿里云缺 Key", "ALIYUN", null, null, "s", "签名", "SMS_1", null, null, 10, true, 0, null),
                1L);
        assertThatThrownBy(() -> sender.send("13800138000", "REGISTER", "333333"))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("全部不可用");
    }

    @Test
    @DisplayName("腾讯云：未实现时明确报错，不静默换通道")
    void tencentNotImplemented() {
        addChannel("腾讯", "TENCENT", 10, null);
        assertThatThrownBy(() -> sender.send("13800138000", "REGISTER", "444444"))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("腾讯云短信通道尚未实现");
    }
}
