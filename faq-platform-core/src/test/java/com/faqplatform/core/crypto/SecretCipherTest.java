package com.faqplatform.core.crypto;

import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 敏感字段加解密：往返一致、随机 IV、篡改与错密钥必须失败、主密钥格式严格校验。
 */
class SecretCipherTest {

    private static final String KEY_HEX = "00112233445566778899aabbccddeeff00112233445566778899aabbccddeeff";

    private final SecretCipher cipher = SecretCipher.fromHex(KEY_HEX).orElseThrow();

    @Test
    void encryptDecryptRoundTrip() {
        String secret = "crm-portal-secret-2026";

        String stored = cipher.encrypt(secret);

        assertTrue(stored.startsWith(SecretCipher.PREFIX), "密文必须带版本前缀");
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
        SecretCipher other = SecretCipher.fromHex(
                "ffeeddccbbaa99887766554433221100ffeeddccbbaa99887766554433221100").orElseThrow();
        String stored = cipher.encrypt("cross-key");

        assertThrows(IllegalArgumentException.class, () -> other.decrypt(stored));
    }

    @Test
    void plainTextIsNotTreatedAsCipher() {
        assertFalse(SecretCipher.isCipher("plain-secret"));
        assertTrue(SecretCipher.isCipher(cipher.encrypt("x")));
        assertThrows(IllegalArgumentException.class, () -> cipher.decrypt("plain-secret"),
                "历史明文不能当密文解，必须按格式直接拒绝");
    }

    @Test
    void blankKeyMeansDisabled() {
        assertEquals(Optional.empty(), SecretCipher.fromHex(""));
        assertEquals(Optional.empty(), SecretCipher.fromHex(null));
    }

    @Test
    void wrongKeyLengthRejected() {
        assertThrows(IllegalArgumentException.class, () -> SecretCipher.fromHex("abcd"));
        assertThrows(IllegalArgumentException.class,
                () -> SecretCipher.fromHex("zz" + "0".repeat(62)), "非十六进制字符必须拒绝");
    }

    @Test
    void previousKeyDecryptsCipherWrittenBeforeRotation() {
        SecretCipher oldKey = SecretCipher.fromHex(
                "ffeeddccbbaa99887766554433221100ffeeddccbbaa99887766554433221100").orElseThrow();
        String writtenWithOldKey = oldKey.encrypt("rotated-secret");

        SecretCipher rotated = cipher.withPrevious(oldKey);

        assertEquals("rotated-secret", rotated.decrypt(writtenWithOldKey), "灰度期必须能读旧密文");
        assertFalse(cipher.decryptsWithCurrentKey(writtenWithOldKey), "旧密文还没被新密钥重写");
        assertTrue(rotated.hasPrevious());
    }

    @Test
    void encryptionAlwaysUsesCurrentKey() {
        SecretCipher oldKey = SecretCipher.fromHex(
                "ffeeddccbbaa99887766554433221100ffeeddccbbaa99887766554433221100").orElseThrow();
        SecretCipher rotated = cipher.withPrevious(oldKey);

        String fresh = rotated.encrypt("new-secret");

        assertEquals("new-secret", cipher.decrypt(fresh), "新密文必须能被当前密钥单独解开");
        assertTrue(cipher.decryptsWithCurrentKey(fresh));
        assertThrows(IllegalArgumentException.class, () -> oldKey.decrypt(fresh),
                "新密文不该再用旧密钥能解，否则灰度永远收不了尾");
    }

    @Test
    void previousEqualToCurrentKeyIsIgnored() {
        SecretCipher sameKey = SecretCipher.fromHex(KEY_HEX).orElseThrow();
        String body = cipher.encrypt("same-key");

        SecretCipher chained = cipher.withPrevious(sameKey);

        assertFalse(chained.hasPrevious(), "新旧配置填成同一把密钥时不该谎报已启用灰度");
        assertEquals("same-key", chained.decrypt(body), "忽略同钥后仍应正常解密");
        assertTrue(chained.decryptsWithCurrentKey(body));
    }

    @Test
    void bothKeysFailingStillReportsError() {
        SecretCipher oldKey = SecretCipher.fromHex(
                "ffeeddccbbaa99887766554433221100ffeeddccbbaa99887766554433221100").orElseThrow();
        SecretCipher stranger = SecretCipher.fromHex(
                "11223344556677889900aabbccddeeff11223344556677889900aabbccddeeff").orElseThrow();
        String writtenByStranger = stranger.encrypt("unknown");

        assertThrows(IllegalArgumentException.class,
                () -> cipher.withPrevious(oldKey).decrypt(writtenByStranger),
                "两把密钥都解不开时必须报错，不能返回乱码");
    }
}
