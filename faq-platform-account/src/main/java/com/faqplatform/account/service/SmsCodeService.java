package com.faqplatform.account.service;

import com.faqplatform.account.config.ConsoleProperties;
import com.faqplatform.account.crypto.PhoneCodec;
import com.faqplatform.core.exception.BizException;
import com.faqplatform.core.exception.ErrorCode;
import com.faqplatform.core.spi.SmsSender;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 短信验证码：发送频控、有效期、尝试次数与一次性消费。
 *
 * <p>验证码本身不落明文，只存 {@code SHA-256(phoneHash:code)}；比对用常量时间比较，
 * 避免按响应时间猜码。频控按「手机号 + 场景」和「IP」两个维度分别计，任一超限即拒绝。
 * {@code sms_code.used}：0 未用、1 已用/作废、2 投递失败（不计入手机号冷却，但仍计入 IP 频控）。</p>
 */
public class SmsCodeService {

    private static final Logger log = LoggerFactory.getLogger(SmsCodeService.class);

    private static final SecureRandom RANDOM = new SecureRandom();

    private static final String SQL_LAST_SENT =
            "SELECT MAX(created_at) FROM sms_code WHERE phone_hash = ? AND scene = ? AND used <> 2";

    private static final String SQL_IP_COUNT = "SELECT COUNT(*) FROM sms_code WHERE ip = ? AND created_at > ?";

    private static final String SQL_INSERT = "INSERT INTO sms_code "
            + "(phone_hash, scene, code_hash, expires_at, used, attempts, ip, created_at) "
            + "VALUES (?, ?, ?, ?, 0, 0, ?, ?)";

    private static final String SQL_LATEST = "SELECT id, code_hash, attempts, expires_at, used FROM sms_code "
            + "WHERE phone_hash = ? AND scene = ? AND used = 0 ORDER BY id DESC LIMIT 1";

    private final JdbcTemplate jdbcTemplate;
    private final ConsoleProperties properties;
    private final SmsSender smsSender;
    private final PhoneCodec phoneCodec;
    private final Clock clock;

    public SmsCodeService(
            JdbcTemplate jdbcTemplate, ConsoleProperties properties, SmsSender smsSender, PhoneCodec phoneCodec) {
        this(jdbcTemplate, properties, smsSender, phoneCodec, Clock.systemUTC());
    }

    /** 测试注入固定时钟，避免等待真实过期时间。 */
    SmsCodeService(
            JdbcTemplate jdbcTemplate,
            ConsoleProperties properties,
            SmsSender smsSender,
            PhoneCodec phoneCodec,
            Clock clock) {
        this.jdbcTemplate = jdbcTemplate;
        this.properties = properties;
        this.smsSender = smsSender;
        this.phoneCodec = phoneCodec;
        this.clock = clock;
    }

    /**
     * 发送验证码并返回明文（仅供 dev 回显，生产不回显）。
     */
    public String send(String phone, String scene, String ip) {
        String normalizedPhone = PhoneCodec.normalize(phone);
        if (!normalizedPhone.matches("1[3-9]\\d{9}")) {
            throw new BizException(ErrorCode.PARAM_INVALID, "手机号格式不正确");
        }
        String phoneHash = phoneCodec.hash(normalizedPhone);
        Instant now = clock.instant();
        assertSendAllowed(phoneHash, scene, ip, now);

        String code = String.format("%06d", RANDOM.nextInt(1_000_000));
        jdbcTemplate.update(
                SQL_INSERT,
                phoneHash,
                scene,
                hashCode(phoneHash, code),
                Timestamp.from(now.plus(properties.smsTtl())),
                ip,
                Timestamp.from(now));
        try {
            smsSender.send(normalizedPhone, scene, code);
        } catch (RuntimeException ex) {
            // used=2 标记投递失败：冷却查询跳过它，用户可以立即重试；IP 频控仍按行计数，挡住刷网关
            jdbcTemplate.update(
                    "UPDATE sms_code SET used = 2 WHERE phone_hash = ? AND scene = ? AND used = 0", phoneHash, scene);
            log.warn(
                    "短信投递失败，已作废本次验证码：scene={} phone={} reason={}",
                    scene,
                    phoneCodec.mask(normalizedPhone),
                    ex.getMessage());
            throw ex;
        }
        log.info("验证码已下发：scene={} phone={} sender={}", scene, phoneCodec.mask(normalizedPhone), smsSender.name());
        return code;
    }

    /**
     * 校验并消费验证码。任何失败都抛 {@link ErrorCode#USR_CODE_INVALID}，不区分
     * "不存在 / 过期 / 错误"，避免给撞码留探测面。
     */
    public void verify(String phoneHash, String scene, String code) {
        if (code == null || code.isBlank()) {
            throw new BizException(ErrorCode.USR_CODE_INVALID);
        }
        Instant now = clock.instant();
        List<CodeRow> rows = jdbcTemplate.query(
                SQL_LATEST,
                (rs, rowNum) -> new CodeRow(
                        rs.getLong("id"),
                        rs.getString("code_hash"),
                        rs.getInt("attempts"),
                        rs.getTimestamp("expires_at").toInstant()),
                phoneHash,
                scene);
        if (rows.isEmpty()) {
            throw new BizException(ErrorCode.USR_CODE_INVALID);
        }
        CodeRow row = rows.get(0);
        if (row.expiresAt().isBefore(now)) {
            jdbcTemplate.update("UPDATE sms_code SET used = 1 WHERE id = ?", row.id());
            throw new BizException(ErrorCode.USR_CODE_INVALID);
        }
        boolean matched = MessageDigest.isEqual(
                hashCode(phoneHash, code.trim()).getBytes(StandardCharsets.UTF_8),
                row.codeHash().getBytes(StandardCharsets.UTF_8));
        if (!matched) {
            int attempts = row.attempts() + 1;
            boolean exhausted = attempts >= properties.smsMaxAttempts();
            jdbcTemplate.update(
                    "UPDATE sms_code SET attempts = ?, used = ? WHERE id = ?", attempts, exhausted ? 1 : 0, row.id());
            throw new BizException(ErrorCode.USR_CODE_INVALID);
        }
        jdbcTemplate.update("UPDATE sms_code SET used = 1 WHERE id = ?", row.id());
    }

    private void assertSendAllowed(String phoneHash, String scene, String ip, Instant now) {
        Timestamp lastSent = jdbcTemplate.queryForObject(SQL_LAST_SENT, Timestamp.class, phoneHash, scene);
        if (lastSent != null) {
            Duration gap = Duration.between(lastSent.toInstant(), now);
            if (gap.compareTo(properties.smsCooldown()) < 0) {
                throw new BizException(ErrorCode.USR_SMS_TOO_FREQUENT);
            }
        }
        if (ip != null && !ip.isBlank()) {
            Integer count = jdbcTemplate.queryForObject(
                    SQL_IP_COUNT, Integer.class, ip, Timestamp.from(now.minus(Duration.ofHours(1))));
            if (count != null && count >= properties.smsPerIpPerHour()) {
                log.warn("验证码发送被 IP 频控拦截：ip={} count={}", ip, count);
                throw new BizException(ErrorCode.USR_SMS_TOO_FREQUENT);
            }
        }
    }

    private static String hashCode(String phoneHash, String code) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest((phoneHash + ":" + code).getBytes(StandardCharsets.UTF_8)));
        } catch (Exception ex) {
            throw new IllegalStateException("验证码哈希失败", ex);
        }
    }

    private record CodeRow(long id, String codeHash, int attempts, Instant expiresAt) {}
}
