package com.faqplatform.openapi.support;

import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 应用密钥加解密：往返一致、随机 IV、篡改与错密钥必须失败、主密钥格式严格校验。
 */
class AppSecretCipherTest {

    private static final String KEY_HEX = "00112233445566778899aabbccddeeff00112233445566778899aabbccddeeff";

    private final AppSecretCipher cipher = AppSecretCipher.fromHex(KEY_HEX).orElseThrow();

    @Test
    void encryptDecryptRoundTrip() {
        String secret = "crm-portal-secret-2026";

        String stored = cipher.encrypt(secret);

        assertTrue(stored.startsWith(AppSecretCipher.PREFIX), "密文必须带版本前缀");
        assertEquals(secret, cipher.decrypt(stored));
    }

    @Test
    void sameInputProducesDifferentCipherText() {
        String secret = "repeatable-secret";

        String first = cipher.encrypt(secret);
        String second = cipher.encrypt(secret);

        assertNotEquals(first, second, "随机 IV：同一密钥两次加密不应产生相同密文");
        assertEquals(secret, cipher.decrypt(first));
        assertEquals(secret, cipher.decrypt(second));
    }

    @Test
    void tamperedCipherTextRejected() {
        String stored = cipher.encrypt("tamper-me");
        char[] chars = stored.toCharArray();
        // 改中段字符：Base64 末位字符的低位是填充位，改它可能解出同样的字节，测试会假绿
        int idx = chars.length / 2;
        chars[idx] = chars[idx] == 'A' ? 'B' : 'A';

        assertThrows(IllegalArgumentException.class, () -> cipher.decrypt(new String(chars)),
                "GCM tag 必须拒绝被篡改的密文");
    }

    @Test
    void anotherKeyCannotDecrypt() {
        AppSecretCipher other = AppSecretCipher.fromHex(
                "ffeeddccbbaa99887766554433221100ffeeddccbbaa99887766554433221100").orElseThrow();
        String stored = cipher.encrypt("cross-key");

        assertThrows(IllegalArgumentException.class, () -> other.decrypt(stored));
    }

    @Test
    void plainTextIsNotTreatedAsCipher() {
        assertFalse(AppSecretCipher.isCipher("plain-secret"));
        assertTrue(AppSecretCipher.isCipher(cipher.encrypt("x")));
        assertThrows(IllegalArgumentException.class, () -> cipher.decrypt("plain-secret"),
                "历史明文不能当密文解，必须按格式直接拒绝");
    }

    @Test
    void blankKeyMeansDisabled() {
        assertEquals(Optional.empty(), AppSecretCipher.fromHex(""));
        assertEquals(Optional.empty(), AppSecretCipher.fromHex(null));
    }

    @Test
    void wrongKeyLengthRejected() {
        assertThrows(IllegalArgumentException.class, () -> AppSecretCipher.fromHex("abcd"));
        assertThrows(IllegalArgumentException.class,
                () -> AppSecretCipher.fromHex("zz" + "0".repeat(62)), "非十六进制字符必须拒绝");
    }
}
