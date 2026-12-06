package com.faqplatform.billing.service;

import com.faqplatform.core.crypto.SecretCipher;
import com.faqplatform.core.exception.BizException;
import com.faqplatform.core.exception.ErrorCode;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 支付通道配置：{@code payment_channel_config} 的唯一读写口。
 *
 * <p>商户号、AppId、网关地址、证书路径都是普通配置；API Key / 商户私钥只以 AES-GCM 密文进
 * {@code api_key_enc}，读取列表只回掩码。真实密钥不进 yml、不进日志、不回显。</p>
 *
 * <p>按 {@code (channel, env)} 唯一：沙箱与生产各一行，切换只改 {@code env} 默认值与启用状态。</p>
 */
public class PaymentChannelConfigService {

    private static final String MASK = "******";

    private final JdbcTemplate jdbc;
    private final SecretCipher cipher;
    private final String defaultEnv;

    public PaymentChannelConfigService(JdbcTemplate jdbc, SecretCipher cipher, String defaultEnv) {
        this.jdbc = jdbc;
        this.cipher = cipher;
        this.defaultEnv = normalizeEnv(defaultEnv);
    }

    public List<ChannelView> list() {
        return jdbc.query(
                "SELECT * FROM payment_channel_config WHERE deleted = 0 ORDER BY channel, env",
                (rs, i) -> new ChannelView(
                        rs.getLong("id"),
                        rs.getString("channel"),
                        rs.getString("env"),
                        rs.getString("merchant_id"),
                        rs.getString("app_id"),
                        rs.getString("notify_url"),
                        rs.getString("gateway_url"),
                        rs.getString("api_key_enc") == null ? null : MASK,
                        rs.getString("cert_path"),
                        rs.getString("serial_no"),
                        rs.getString("private_key_path"),
                        rs.getString("platform_cert_path"),
                        rs.getBoolean("enabled"),
                        rs.getString("remark"),
                        rs.getTimestamp("updated_at") == null
                                ? null
                                : rs.getTimestamp("updated_at").toInstant()));
    }

    /** 网关运行时取配置：只有启用行才返回，避免半配置状态被拿去下单。 */
    public Optional<ChannelConfig> resolve(String channel, String env) {
        String ch = normalizeChannel(channel);
        String e = normalizeEnv(env == null ? defaultEnv : env);
        return jdbc
                .query(
                        "SELECT * FROM payment_channel_config WHERE channel = ? AND env = ? AND enabled = 1 AND deleted = 0",
                        (rs, i) -> new ChannelConfig(
                                ch,
                                e,
                                rs.getString("merchant_id"),
                                rs.getString("app_id"),
                                rs.getString("notify_url"),
                                rs.getString("gateway_url"),
                                decrypt(rs.getString("api_key_enc")),
                                rs.getString("cert_path"),
                                rs.getString("serial_no"),
                                rs.getString("private_key_path"),
                                rs.getString("platform_cert_path")),
                        ch,
                        e)
                .stream()
                .findFirst();
    }

    public String defaultEnv() {
        return defaultEnv;
    }

    /**
     * 新增或按 {@code (channel, env)} 覆盖。blank 的 apiKey 表示沿用旧密文；
     * 首次配置密钥但服务端没有主密钥时直接拒绝，避免把明文写进库。
     */
    public ChannelView save(SaveCommand command, Long operator) {
        String channel = normalizeChannel(command.channel());
        String env = normalizeEnv(command.env());
        if (command.merchantId() == null || command.merchantId().isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "商户号不能为空");
        }
        String encrypted = null;
        if (command.apiKey() != null && !command.apiKey().isBlank()) {
            if (cipher == null) {
                throw new BizException(ErrorCode.PARAM_INVALID, "未配置主密钥 FAQ_APP_SECRET_KEY，无法保存渠道密钥");
            }
            encrypted = cipher.encrypt(command.apiKey().trim());
        }
        Integer exists = jdbc.queryForObject(
                "SELECT COUNT(1) FROM payment_channel_config WHERE channel = ? AND env = ? AND deleted = 0",
                Integer.class,
                channel,
                env);
        if (exists != null && exists > 0) {
            jdbc.update(
                    "UPDATE payment_channel_config SET merchant_id = ?, app_id = ?, notify_url = ?, gateway_url = ?, "
                            + "api_key_enc = COALESCE(?, api_key_enc), cert_path = ?, serial_no = ?, private_key_path = ?, "
                            + "platform_cert_path = ?, enabled = ?, remark = ?, updated_by = ? "
                            + "WHERE channel = ? AND env = ? AND deleted = 0",
                    command.merchantId().trim(),
                    trimToNull(command.appId()),
                    trimToNull(command.notifyUrl()),
                    trimToNull(command.gatewayUrl()),
                    encrypted,
                    trimToNull(command.certPath()),
                    trimToNull(command.serialNo()),
                    trimToNull(command.privateKeyPath()),
                    trimToNull(command.platformCertPath()),
                    command.enabled(),
                    trimToNull(command.remark()),
                    operator,
                    channel,
                    env);
        } else {
            jdbc.update(
                    "INSERT INTO payment_channel_config (channel, env, merchant_id, app_id, notify_url, gateway_url, "
                            + "api_key_enc, cert_path, serial_no, private_key_path, platform_cert_path, enabled, remark, "
                            + "created_by, updated_by) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    channel,
                    env,
                    command.merchantId().trim(),
                    trimToNull(command.appId()),
                    trimToNull(command.notifyUrl()),
                    trimToNull(command.gatewayUrl()),
                    encrypted,
                    trimToNull(command.certPath()),
                    trimToNull(command.serialNo()),
                    trimToNull(command.privateKeyPath()),
                    trimToNull(command.platformCertPath()),
                    command.enabled(),
                    trimToNull(command.remark()),
                    operator,
                    operator);
        }
        return list().stream()
                .filter(v -> channel.equals(v.channel()) && env.equals(v.env()))
                .findFirst()
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "配置已写入但读取失败"));
    }

    /** 软删；已启用的通道被删后立即从门户可选列表消失。 */
    public void delete(long id, Long operator) {
        jdbc.update(
                "UPDATE payment_channel_config SET deleted = 1, enabled = 0, updated_by = ? WHERE id = ? AND deleted = 0",
                operator,
                id);
    }

    private String decrypt(String stored) {
        if (stored == null || stored.isBlank()) {
            return null;
        }
        if (!SecretCipher.isCipher(stored)) {
            throw new IllegalStateException("payment_channel_config.api_key_enc 不是 v1 密文，请重新保存密钥");
        }
        if (cipher == null) {
            throw new IllegalStateException("未配置主密钥，无法解密渠道密钥");
        }
        return cipher.decrypt(stored);
    }

    private static String normalizeChannel(String channel) {
        String ch = channel == null ? "" : channel.trim().toUpperCase();
        if (!"WECHAT".equals(ch) && !"ALIPAY".equals(ch)) {
            throw new BizException(ErrorCode.PARAM_INVALID, "channel 只支持 WECHAT/ALIPAY");
        }
        return ch;
    }

    private static String normalizeEnv(String env) {
        String e = env == null ? "" : env.trim().toUpperCase();
        return "PROD".equals(e) ? "PROD" : "SANDBOX";
    }

    private static String trimToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    /** 运行时视图：含解密后的 apiKey，只允许网关内部使用。 */
    public record ChannelConfig(
            String channel,
            String env,
            String merchantId,
            String appId,
            String notifyUrl,
            String gatewayUrl,
            String apiKey,
            String certPath,
            String serialNo,
            String privateKeyPath,
            String platformCertPath) {

        public boolean hasKeys() {
            return readable(privateKeyPath) && readable(platformCertPath);
        }

        private static boolean readable(String path) {
            return path != null && !path.isBlank() && java.nio.file.Files.isReadable(java.nio.file.Path.of(path));
        }
    }

    /** 平台侧展示视图：apiKey 只回掩码。 */
    public record ChannelView(
            long id,
            String channel,
            String env,
            String merchantId,
            String appId,
            String notifyUrl,
            String gatewayUrl,
            String apiKeyMasked,
            String certPath,
            String serialNo,
            String privateKeyPath,
            String platformCertPath,
            boolean enabled,
            String remark,
            Instant updatedAt) {}

    /** @param apiKey 明文密钥；null/blank 表示沿用已存密文 */
    public record SaveCommand(
            String channel,
            String env,
            String merchantId,
            String appId,
            String notifyUrl,
            String gatewayUrl,
            String apiKey,
            String certPath,
            String serialNo,
            String privateKeyPath,
            String platformCertPath,
            boolean enabled,
            String remark) {}
}
