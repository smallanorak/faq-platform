package com.faqplatform.openapi.support;

import com.faqplatform.core.crypto.SecretCipher;

import java.util.Optional;

/**
 * 已迁移到 {@link SecretCipher}（core 模块，WebHook 签名密钥与接入凭据共用同一把主密钥）。
 *
 * <p>本类只剩一层委托，保留是为了不打断既有引用与测试；新代码一律直接用
 * {@code SecretCipher}，这个壳会在后续版本删除。</p>
 *
 * @deprecated 用 {@link SecretCipher} 代替
 */
@Deprecated(forRemoval = true)
public final class AppSecretCipher {

    public static final String PREFIX = SecretCipher.PREFIX;

    private final SecretCipher delegate;

    private AppSecretCipher(SecretCipher delegate) {
        this.delegate = delegate;
    }

    public static Optional<AppSecretCipher> fromHex(String hex) {
        return SecretCipher.fromHex(hex).map(AppSecretCipher::new);
    }

    public String encrypt(String plain) {
        return delegate.encrypt(plain);
    }

    public String decrypt(String stored) {
        return delegate.decrypt(stored);
    }

    public static boolean isCipher(String stored) {
        return SecretCipher.isCipher(stored);
    }
}
