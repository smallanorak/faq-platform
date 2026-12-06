package com.faqplatform.account.crypto;

import static org.assertj.core.api.Assertions.assertThat;

import com.faqplatform.core.crypto.SecretCipher;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 手机号：归一化、掩码、带 pepper 的哈希稳定性、可选加密。
 */
class PhoneCodecTest {

    private static final String KEY = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";

    @Test
    @DisplayName("归一化去除非数字与 86 前缀")
    void normalizes() {
        assertThat(PhoneCodec.normalize(" 138 0013 8000 ")).isEqualTo("13800138000");
        assertThat(PhoneCodec.normalize("+86 138-0013-8000")).isEqualTo("13800138000");
        assertThat(PhoneCodec.normalize(null)).isEmpty();
    }

    @Test
    @DisplayName("掩码保留前 3 后 4")
    void masks() {
        PhoneCodec codec = new PhoneCodec("pepper", null);
        assertThat(codec.mask("13800138000")).isEqualTo("138****8000");
        assertThat(codec.mask("123")).isEqualTo("123");
    }

    @Test
    @DisplayName("同一 pepper 哈希稳定，不同 pepper 哈希不同")
    void hashIsPepperDependent() {
        PhoneCodec first = new PhoneCodec("pepper-a", null);
        PhoneCodec second = new PhoneCodec("pepper-b", null);

        assertThat(first.hash("13800138000")).hasSize(64).isEqualTo(first.hash("138 0013 8000"));
        assertThat(first.hash("13800138000")).isNotEqualTo(second.hash("13800138000"));
    }

    @Test
    @DisplayName("配置主密钥后可加密并解回；未配置时只留掩码")
    void encryptsOnlyWithKey() {
        SecretCipher cipher = SecretCipher.fromHex(KEY).orElseThrow();
        PhoneCodec withKey = new PhoneCodec("pepper", cipher);

        String stored = withKey.encrypt("13800138000");
        assertThat(stored).startsWith("v1:");
        assertThat(withKey.decrypt(stored)).contains("13800138000");
        assertThat(withKey.decrypt("broken")).isEmpty();

        PhoneCodec withoutKey = new PhoneCodec("pepper", null);
        assertThat(withoutKey.encrypt("13800138000")).isNull();
        assertThat(withoutKey.decrypt("v1:whatever")).isEmpty();
    }
}
