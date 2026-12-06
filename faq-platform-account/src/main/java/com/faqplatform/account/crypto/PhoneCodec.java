package com.faqplatform.account.crypto;

import com.faqplatform.core.crypto.SecretCipher;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Optional;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 手机号的双形态处理：哈希用于检索、密文用于回显。
 *
 * <p>手机号空间只有 11 位，裸 SHA-256 可以被彩虹表直接反查，所以唯一键用带服务端 pepper 的
 * HMAC。pepper 丢失只影响"找回手机号"，不影响登录：登录靠哈希比对，不靠解密。</p>
 *
 * <p>未配置主密钥时 {@code encrypt} 返回 null，库里只留掩码——这是有意的降级：
 * 宁可门户看不到完整号码，也不把明文写进库。</p>
 */
public final class PhoneCodec {

    private static final Logger log = LoggerFactory.getLogger(PhoneCodec.class);

    /** 仅用于本机演示；生产必须通过 FAQ_CONSOLE_PHONE_PEPPER 覆盖。 */
    private static final String DEV_PEPPER = "faq-console-dev-pepper";

    private final byte[] pepper;
    private final SecretCipher cipher;

    public PhoneCodec(String pepper, SecretCipher cipher) {
        String normalized = pepper == null || pepper.isBlank() ? null : pepper.trim();
        if (normalized == null) {
            log.warn("faq.console.phone-pepper 未配置，手机号哈希使用开发默认 pepper；生产环境必须覆盖");
            normalized = DEV_PEPPER;
        }
        this.pepper = normalized.getBytes(StandardCharsets.UTF_8);
        this.cipher = cipher;
    }

    /** HMAC-SHA256(pepper, 归一化手机号)，小写十六进制。 */
    public String hash(String phone) {
        String normalized = normalize(phone);
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(pepper, "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(normalized.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception ex) {
            throw new IllegalStateException("手机号哈希失败", ex);
        }
    }

    /** 138****8000；长度不足时原样返回，避免下标越界把注册流程打断。 */
    public String mask(String phone) {
        String normalized = normalize(phone);
        if (normalized.length() < 7) {
            return normalized;
        }
        return normalized.substring(0, 3) + "****" + normalized.substring(normalized.length() - 4);
    }

    /** 加密手机号；未配置主密钥时返回 null，只存掩码。 */
    public String encrypt(String phone) {
        if (cipher == null) {
            return null;
        }
        return cipher.encrypt(normalize(phone));
    }

    /** 解密；未配置主密钥或密文不可用时返回 empty，不抛给调用方。 */
    public Optional<String> decrypt(String stored) {
        if (cipher == null || stored == null || stored.isBlank()) {
            return Optional.empty();
        }
        try {
            return Optional.of(cipher.decrypt(stored));
        } catch (RuntimeException ex) {
            log.warn("手机号密文解密失败，已忽略：{}", ex.getMessage());
            return Optional.empty();
        }
    }

    /** 去掉空格、横线与国际区号前缀，只保留 11 位大陆号码。 */
    public static String normalize(String phone) {
        if (phone == null) {
            return "";
        }
        String digits = phone.replaceAll("[^0-9]", "");
        if (digits.length() > 11 && digits.startsWith("86")) {
            digits = digits.substring(2);
        }
        return digits.toLowerCase(Locale.ROOT);
    }

    /** 生成会话/CSRF 用的随机串：32 字节 Base64URL，无填充。 */
    public static String randomToken() {
        byte[] raw = new byte[32];
        new SecureRandom().nextBytes(raw);
        return java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
    }
}
