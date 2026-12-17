package com.faqplatform.account.service;

import com.faqplatform.core.crypto.SecretCipher;
import com.faqplatform.core.exception.BizException;
import com.faqplatform.core.exception.ErrorCode;
import java.sql.Date;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 短信通道池：按优先级挑可用通道，打满额度或连续失败就跳到下一条。
 *
 * <p>运营可以配多条通道（阿里云、腾讯云、自建网关），一条失效自动切下一条，
 * 免费额度用完也不会把注册入口整条打断。熔断只影响挑选，不删配置：连续失败达到阈值后
 * 冷却一段时间，期间跳过该通道；任一次成功即清零重新参与。</p>
 *
 * <p>密钥列存 AES-GCM 密文，列表接口只回显是否已配置；明文只在保存时经过一次内存。</p>
 */
public class SmsChannelService {

    private static final Logger log = LoggerFactory.getLogger(SmsChannelService.class);

    /** 连续失败达到该次数后熔断。 */
    static final int FAIL_THRESHOLD = 5;

    /** 熔断冷却时长。 */
    static final java.time.Duration COOLDOWN = java.time.Duration.ofMinutes(5);

    private static final String SQL_LIST = "SELECT * FROM sms_channel WHERE deleted = 0 ORDER BY priority, id";

    private static final String SQL_INSERT = "INSERT INTO sms_channel "
            + "(name, provider, endpoint, app_key, app_secret_enc, sign_name, template_code, template_body, ext_json, "
            + "priority, enabled, daily_quota, remark, created_by, updated_by) "
            + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";

    private final JdbcTemplate jdbc;
    private final SecretCipher cipher;
    private final Clock clock;

    public SmsChannelService(JdbcTemplate jdbc, SecretCipher cipher) {
        this(jdbc, cipher, Clock.systemUTC());
    }

    SmsChannelService(JdbcTemplate jdbc, SecretCipher cipher, Clock clock) {
        this.jdbc = jdbc;
        this.cipher = cipher;
        this.clock = clock;
    }

    /** 运营列表：不回传密钥明文，只告诉前端"已配置"。 */
    public List<ChannelView> list() {
        return jdbc.query(
                SQL_LIST,
                (rs, i) -> new ChannelView(
                        rs.getLong("id"),
                        rs.getString("name"),
                        rs.getString("provider"),
                        rs.getString("endpoint"),
                        rs.getString("app_key"),
                        rs.getString("app_secret_enc") != null
                                && !rs.getString("app_secret_enc").isBlank(),
                        rs.getString("sign_name"),
                        rs.getString("template_code"),
                        rs.getString("template_body"),
                        rs.getInt("priority"),
                        rs.getBoolean("enabled"),
                        rs.getInt("daily_quota"),
                        rs.getInt("used_today"),
                        rs.getInt("fail_count"),
                        rs.getString("last_error"),
                        rs.getString("remark")));
    }

    public ChannelView create(SaveCommand command, Long operatorId) {
        Validated v = validate(command);
        jdbc.update(
                SQL_INSERT,
                v.name(),
                v.provider(),
                v.endpoint(),
                v.appKey(),
                encrypt(v.appSecret()),
                v.signName(),
                v.templateCode(),
                v.templateBody(),
                v.extJson(),
                v.priority(),
                v.enabled(),
                v.dailyQuota(),
                v.remark(),
                operatorId,
                operatorId);
        return list().stream()
                .filter(c -> c.name().equals(v.name()))
                .findFirst()
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "通道创建后读取失败"));
    }

    public ChannelView update(long id, SaveCommand command, Long operatorId) {
        Validated v = validate(command);
        String secret = v.appSecret();
        if (secret == null) {
            // 没传密钥表示沿用旧值，避免运营改个优先级还要重新贴一遍 AppSecret
            secret = jdbc.query(
                    "SELECT app_secret_enc FROM sms_channel WHERE id = ? AND deleted = 0",
                    rs -> rs.next() ? rs.getString(1) : null,
                    id);
        } else {
            secret = encrypt(secret);
        }
        int updated = jdbc.update(
                "UPDATE sms_channel SET name = ?, provider = ?, endpoint = ?, app_key = ?, app_secret_enc = ?, "
                        + "sign_name = ?, template_code = ?, template_body = ?, ext_json = ?, priority = ?, "
                        + "enabled = ?, daily_quota = ?, remark = ?, updated_by = ?, fail_count = 0, last_error = NULL "
                        + "WHERE id = ? AND deleted = 0",
                v.name(),
                v.provider(),
                v.endpoint(),
                v.appKey(),
                secret,
                v.signName(),
                v.templateCode(),
                v.templateBody(),
                v.extJson(),
                v.priority(),
                v.enabled(),
                v.dailyQuota(),
                v.remark(),
                operatorId,
                id);
        if (updated == 0) {
            throw new BizException(ErrorCode.NOT_FOUND, "短信通道不存在");
        }
        return list().stream()
                .filter(c -> c.id() == id)
                .findFirst()
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "通道读取失败"));
    }

    public void delete(long id, Long operatorId) {
        jdbc.update("UPDATE sms_channel SET deleted = 1, updated_by = ? WHERE id = ? AND deleted = 0", operatorId, id);
    }

    /** 按优先级挑出本次要尝试的通道；额度打满、熔断中、未启用的都跳过。 */
    public List<Channel> pickable() {
        List<Channel> all;
        try {
            all = jdbc.query(
                    SQL_LIST,
                    (rs, i) -> new Channel(
                            rs.getLong("id"),
                            rs.getString("name"),
                            rs.getString("provider"),
                            rs.getString("endpoint"),
                            rs.getString("app_key"),
                            rs.getString("app_secret_enc"),
                            rs.getString("sign_name"),
                            rs.getString("template_code"),
                            rs.getString("template_body"),
                            rs.getString("ext_json"),
                            rs.getBoolean("enabled"),
                            rs.getInt("daily_quota"),
                            rs.getInt("used_today"),
                            rs.getObject("used_date") == null
                                    ? null
                                    : rs.getDate("used_date").toLocalDate(),
                            rs.getInt("fail_count"),
                            rs.getTimestamp("last_error_at") == null
                                    ? null
                                    : rs.getTimestamp("last_error_at").toInstant()));
        } catch (DataAccessException missingTable) {
            return List.of();
        }
        LocalDate today = LocalDate.now();
        Instant now = clock.instant();
        return all.stream()
                .filter(Channel::enabled)
                .filter(c -> quotaLeft(c, today))
                .filter(c -> !circuitOpen(c, now))
                .toList();
    }

    private static boolean quotaLeft(Channel c, LocalDate today) {
        if (c.dailyQuota() <= 0) {
            return true;
        }
        int used = today.equals(c.usedDate()) ? c.usedToday() : 0;
        return used < c.dailyQuota();
    }

    private static boolean circuitOpen(Channel c, Instant now) {
        if (c.failCount() < FAIL_THRESHOLD || c.lastErrorAt() == null) {
            return false;
        }
        return c.lastErrorAt().plus(COOLDOWN).isAfter(now);
    }

    /** 发送成功：清零连续失败、累加当日用量。 */
    public void recordSuccess(Channel channel) {
        LocalDate today = LocalDate.now();
        try {
            jdbc.update(
                    "UPDATE sms_channel SET used_today = CASE WHEN used_date = ? THEN used_today + 1 ELSE 1 END, "
                            + "used_date = ?, fail_count = 0, last_error = NULL, last_error_at = NULL WHERE id = ?",
                    Date.valueOf(today),
                    Date.valueOf(today),
                    channel.id());
        } catch (DataAccessException ex) {
            log.debug("记录短信通道用量失败：{}", ex.getMessage());
        }
    }

    /** 发送失败：累加连续失败与错误摘要，达到阈值即进入冷却。 */
    public void recordFailure(Channel channel, String error) {
        try {
            jdbc.update(
                    "UPDATE sms_channel SET fail_count = fail_count + 1, last_error = ?, "
                            + "last_error_at = CURRENT_TIMESTAMP(3) WHERE id = ?",
                    truncate(error, 500),
                    channel.id());
        } catch (DataAccessException ex) {
            log.debug("记录短信通道失败失败：{}", ex.getMessage());
        }
    }

    /** 发送流水：只留结果与错误摘要，不落验证码。 */
    public void writeLog(String phoneHash, String scene, Channel channel, boolean success, String code, String error) {
        try {
            jdbc.update(
                    "INSERT INTO sms_send_log (phone_hash, scene, channel_id, provider, success, response_code, error) "
                            + "VALUES (?, ?, ?, ?, ?, ?, ?)",
                    phoneHash,
                    scene,
                    channel == null ? null : channel.id(),
                    channel == null ? null : channel.provider(),
                    success,
                    truncate(code, 64),
                    truncate(error, 500));
        } catch (DataAccessException ex) {
            log.debug("写短信流水失败：{}", ex.getMessage());
        }
    }

    /** 解密通道密钥；主密钥缺失时明确报错，不静默用空密钥发请求。 */
    public String secret(Channel channel) {
        if (channel.appSecretEnc() == null || channel.appSecretEnc().isBlank()) {
            return null;
        }
        if (cipher == null) {
            throw new BizException(ErrorCode.SYSTEM_ERROR, "未配置 faq.openapi.secret-key，无法解密短信通道密钥");
        }
        return cipher.decrypt(channel.appSecretEnc());
    }

    private String encrypt(String plain) {
        if (plain == null || plain.isBlank()) {
            return null;
        }
        if (cipher == null) {
            throw new BizException(ErrorCode.SYSTEM_ERROR, "未配置 faq.openapi.secret-key，拒绝明文保存短信密钥");
        }
        return cipher.encrypt(plain);
    }

    private static Validated validate(SaveCommand c) {
        String name = c.name() == null ? "" : c.name().trim();
        if (name.isEmpty() || name.length() > 64) {
            throw new BizException(ErrorCode.PARAM_INVALID, "通道名必填且不超过 64 字符");
        }
        String provider = c.provider() == null ? "" : c.provider().trim().toUpperCase();
        if (!"GENERIC_HTTP".equals(provider) && !"ALIYUN".equals(provider) && !"TENCENT".equals(provider)) {
            throw new BizException(ErrorCode.PARAM_INVALID, "provider 只能是 GENERIC_HTTP / ALIYUN / TENCENT");
        }
        String endpoint = trimToNull(c.endpoint());
        if ("GENERIC_HTTP".equals(provider)) {
            if (endpoint == null || !(endpoint.startsWith("http://") || endpoint.startsWith("https://"))) {
                throw new BizException(ErrorCode.PARAM_INVALID, "GENERIC_HTTP 必须填 http/https 网关地址");
            }
        }
        return new Validated(
                name,
                provider,
                endpoint,
                trimToNull(c.appKey()),
                trimToNull(c.appSecret()),
                trimToNull(c.signName()),
                trimToNull(c.templateCode()),
                trimToNull(c.templateBody()),
                trimToNull(c.extJson()),
                c.priority(),
                c.enabled(),
                Math.max(c.dailyQuota(), 0),
                trimToNull(c.remark()));
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static String truncate(String value, int max) {
        if (value == null) {
            return null;
        }
        return value.length() <= max ? value : value.substring(0, max);
    }

    /**
     * @param name         通道名，2-64 字，仅用于运营区分
     * @param provider     GENERIC_HTTP / ALIYUN / TENCENT
     * @param endpoint     GENERIC_HTTP 必填，其余可空
     * @param appKey       AccessKey 或网关分配的 key
     * @param appSecret    密钥；更新时留空表示沿用旧值
     * @param signName     短信签名
     * @param templateCode 模板编号
     * @param templateBody GENERIC_HTTP 模板正文，含 {code} 占位
     * @param extJson      扩展参数
     * @param priority     越小越先尝试
     * @param enabled      是否启用
     * @param dailyQuota   每日额度，0 不限
     * @param remark       备注
     */
    public record SaveCommand(
            String name,
            String provider,
            String endpoint,
            String appKey,
            String appSecret,
            String signName,
            String templateCode,
            String templateBody,
            String extJson,
            int priority,
            boolean enabled,
            int dailyQuota,
            String remark) {}

    public record ChannelView(
            long id,
            String name,
            String provider,
            String endpoint,
            String appKey,
            boolean secretConfigured,
            String signName,
            String templateCode,
            String templateBody,
            int priority,
            boolean enabled,
            int dailyQuota,
            int usedToday,
            int failCount,
            String lastError,
            String remark) {}

    /** 发送时用的完整通道视图，含密文密钥，不给前端。 */
    public record Channel(
            long id,
            String name,
            String provider,
            String endpoint,
            String appKey,
            String appSecretEnc,
            String signName,
            String templateCode,
            String templateBody,
            String extJson,
            boolean enabled,
            int dailyQuota,
            int usedToday,
            LocalDate usedDate,
            int failCount,
            Instant lastErrorAt) {}

    private record Validated(
            String name,
            String provider,
            String endpoint,
            String appKey,
            String appSecret,
            String signName,
            String templateCode,
            String templateBody,
            String extJson,
            int priority,
            boolean enabled,
            int dailyQuota,
            String remark) {}
}
