package com.faqplatform.account.crypto;

import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;

/**
 * 门户口令哈希：PBKDF2-HMAC-SHA256。
 *
 * <p>为什么不用 BCrypt/Argon2：JDK 自带 PBKDF2，不新增依赖，私有化离线交付不担心包体积与
 * 本地库编译；迭代次数写在密文前缀里，后续调高迭代只需改常量，老口令仍能校验。</p>
 *
 * <p>格式：{@code pbkdf2$<iter>$<base64 salt>$<base64 hash>}。迭代次数随密文存，
 * 换算法或调参时按前缀分流，不做全量重算。</p>
 */
public final class PasswordHasher {

    /** OWASP 2023 对 PBKDF2-HMAC-SHA256 的建议值。 */
    static final int ITERATIONS = 310_000;

    private static final String PREFIX = "pbkdf2";

    private static final int SALT_BYTES = 16;

    private static final int HASH_BITS = 256;

    private static final SecureRandom RANDOM = new SecureRandom();

    public String hash(String rawPassword) {
        if (rawPassword == null || rawPassword.isEmpty()) {
            throw new IllegalArgumentException("口令不能为空");
        }
        byte[] salt = new byte[SALT_BYTES];
        RANDOM.nextBytes(salt);
        byte[] hash = derive(rawPassword, salt, ITERATIONS);
        return PREFIX + "$" + ITERATIONS + "$" + Base64.getEncoder().encodeToString(salt) + "$"
                + Base64.getEncoder().encodeToString(hash);
    }

    /**
     * 校验口令。密文格式非法或算法不支持时返回 false，不抛异常：
     * 登录分支只需要「能不能过」，把格式错误暴露给调用方只会变成信息泄露。
     */
    public boolean matches(String rawPassword, String stored) {
        if (rawPassword == null || stored == null || stored.isBlank()) {
            return false;
        }
        String[] parts = stored.split("\\$");
        if (parts.length != 4 || !PREFIX.equals(parts[0])) {
            return false;
        }
        try {
            int iterations = Integer.parseInt(parts[1]);
            byte[] salt = Base64.getDecoder().decode(parts[2]);
            byte[] expected = Base64.getDecoder().decode(parts[3]);
            byte[] actual = derive(rawPassword, salt, iterations);
            return MessageDigest.isEqual(expected, actual);
        } catch (RuntimeException ex) {
            return false;
        }
    }

    private static byte[] derive(String rawPassword, byte[] salt, int iterations) {
        PBEKeySpec spec = new PBEKeySpec(rawPassword.toCharArray(), salt, iterations, HASH_BITS);
        try {
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
                    .generateSecret(spec)
                    .getEncoded();
        } catch (Exception ex) {
            throw new IllegalStateException("口令哈希失败", ex);
        } finally {
            spec.clearPassword();
        }
    }

    /** 校验用：判断密文的迭代次数是否已低于当前基线，便于后续做登录时静默升级。 */
    public boolean needsRehash(String stored) {
        if (stored == null) {
            return true;
        }
        String[] parts = stored.split("\\$");
        if (parts.length != 4) {
            return true;
        }
        try {
            return Integer.parseInt(parts[1]) < ITERATIONS;
        } catch (NumberFormatException ex) {
            return true;
        }
    }
}
