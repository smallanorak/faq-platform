package com.faqplatform.core.crypto;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Optional;

/**
 * 敏感字段的对称加解密（AES-256-GCM），接入凭据与 WebHook 签名密钥共用。
 *
 * <p>为什么用 GCM 而不是 CBC：需要密文自带完整性校验，避免有人直接改库里的密文导致
 * 解密出一段乱码当作密钥使用。GCM 的 tag 会拒绝任何未被主密钥签发的密文。</p>
 *
 * <p>密文格式：{@code v1:base64(iv(12B) || ciphertext || tag(16B))}。前缀是版本位，
 * 之后换算法或换 IV 长度时可以按前缀分流，不必做数据迁移。</p>
 *
 * <p>主密钥由 {@code faq.openapi.secret-key}（默认绑定环境变量 {@code FAQ_APP_SECRET_KEY}）提供，
 * 要求 64 位十六进制（32 字节）。未配置时 {@link #fromHex(String)} 返回 empty，此时库内密文字段一律不可用。</p>
 *
 * <p>轮换灰度：{@link #withPrevious(SecretCipher)} 可链上一把旧密钥，解密先试当前密钥、失败才回落，
 * 加密永远用当前密钥。旧密钥只该来自 {@code faq.openapi.secret-key-previous}，收尾后摘掉即可。</p>
 */
public final class SecretCipher {

    /** 密文版本前缀，解密时按前缀校验，避免把旧明文当密文解。 */
    public static final String PREFIX = "v1:";

    private static final String TRANSFORMATION = "AES/GCM/NoPadding";

    private static final int IV_BYTES = 12;

    private static final int TAG_BITS = 128;

    private static final int KEY_BYTES = 32;

    private static final SecureRandom RANDOM = new SecureRandom();

    private final SecretKeySpec key;

    /**
     * 上一把主密钥：只在轮换灰度期使用，解密失败时回落再试一次；加密永远用当前密钥。
     * 灰度收尾（库内密文都用新密钥重写）后把它从配置里摘掉即可。
     */
    private final SecretCipher previous;

    private SecretCipher(SecretKeySpec key, SecretCipher previous) {
        this.key = key;
        this.previous = previous;
    }

    /**
     * 从十六进制主密钥构造。长度不是 64 个 hex 字符时直接拒绝——静默截断/补零会让不同环境
     * 的密钥"看起来能用"，直到跨环境解密失败才发现。
     */
    public static Optional<SecretCipher> fromHex(String hex) {
        if (hex == null || hex.isBlank()) {
            return Optional.empty();
        }
        String normalized = hex.trim();
        if (normalized.length() != KEY_BYTES * 2 || !normalized.matches("[0-9a-fA-F]+")) {
            throw new IllegalArgumentException("主密钥必须是 64 位十六进制字符（32 字节），"
                    + "生成方式：openssl rand -hex 32");
        }
        byte[] raw = new byte[KEY_BYTES];
        for (int i = 0; i < KEY_BYTES; i++) {
            raw[i] = (byte) Integer.parseInt(normalized.substring(i * 2, i * 2 + 2), 16);
        }
        return Optional.of(new SecretCipher(new SecretKeySpec(raw, "AES"), null));
    }

    /**
     * 链上上一把主密钥：解不开的密文再用旧密钥试一次，用于主密钥轮换的灰度期。
     * 传 null、传自身、或传同一把密钥时返回自身——把新旧配置填成同一个值是常见误操作，
     * 此时没有可灰度的旧密文，链上去只会让日志谎报"已启用灰度"。
     */
    public SecretCipher withPrevious(SecretCipher old) {
        if (old == null || old == this || sameKey(old)) {
            return this;
        }
        return new SecretCipher(this.key, old);
    }

    private boolean sameKey(SecretCipher other) {
        return MessageDigest.isEqual(this.key.getEncoded(), other.key.getEncoded());
    }

    public boolean hasPrevious() {
        return previous != null;
    }

    /** 加密并返回带版本前缀的密文。 */
    public String encrypt(String plain) {
        if (plain == null) {
            throw new IllegalArgumentException("待加密的内容不能为 null");
        }
        try {
            byte[] iv = new byte[IV_BYTES];
            RANDOM.nextBytes(iv);
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, iv));
            byte[] encrypted = cipher.doFinal(plain.getBytes(StandardCharsets.UTF_8));
            byte[] combined = new byte[iv.length + encrypted.length];
            System.arraycopy(iv, 0, combined, 0, iv.length);
            System.arraycopy(encrypted, 0, combined, iv.length, encrypted.length);
            return PREFIX + Base64.getEncoder().encodeToString(combined);
        } catch (Exception ex) {
            throw new IllegalStateException("敏感字段加密失败", ex);
        }
    }

    /** 解密；当前密钥解不开时回落上一把主密钥（灰度期）。都失败才抛 {@link IllegalArgumentException}。 */
    public String decrypt(String stored) {
        try {
            return doDecrypt(stored);
        } catch (IllegalArgumentException currentKeyFailure) {
            if (previous == null) {
                throw currentKeyFailure;
            }
            try {
                return previous.doDecrypt(stored);
            } catch (IllegalArgumentException ignored) {
                // 两把都解不开：报当前密钥的错，避免把"旧密钥也没解出来"当成用户操作问题
                throw currentKeyFailure;
            }
        }
    }

    /** 只用当前密钥解（不回落），用于判断某条密文是否已经被新密钥重写。 */
    public boolean decryptsWithCurrentKey(String stored) {
        try {
            doDecrypt(stored);
            return true;
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }

    private String doDecrypt(String stored) {
        if (stored == null || !stored.startsWith(PREFIX)) {
            throw new IllegalArgumentException("不是 v1 格式的密文");
        }
        try {
            byte[] combined = Base64.getDecoder().decode(stored.substring(PREFIX.length()));
            if (combined.length <= IV_BYTES) {
                throw new IllegalArgumentException("密文长度不足");
            }
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, combined, 0, IV_BYTES));
            byte[] plain = cipher.doFinal(combined, IV_BYTES, combined.length - IV_BYTES);
            return new String(plain, StandardCharsets.UTF_8);
        } catch (IllegalArgumentException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new IllegalArgumentException("敏感字段解密失败（主密钥不匹配或密文被篡改）", ex);
        }
    }

    /** 是否为密文格式。用于区分历史明文行与加密之后的行。 */
    public static boolean isCipher(String stored) {
        return stored != null && stored.startsWith(PREFIX);
    }
}
