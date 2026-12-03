package com.faqplatform.openapi.support;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;

/**
 * 签名工具。签名串固定为：
 * <pre>appId + "\n" + timestamp + "\n" + nonce + "\n" + body</pre>
 * 使用 HMAC-SHA256，输出小写十六进制。
 */
public final class SignatureVerifier {

    private static final String ALGORITHM = "HmacSHA256";

    private SignatureVerifier() {
    }

    public static String sign(String secret, String appId, String timestamp, String nonce, String body) {
        String content = appId + "\n" + timestamp + "\n" + nonce + "\n" + (body == null ? "" : body);
        try {
            Mac mac = Mac.getInstance(ALGORITHM);
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), ALGORITHM));
            byte[] digest = mac.doFinal(content.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException | java.security.InvalidKeyException ex) {
            throw new IllegalStateException("签名计算失败", ex);
        }
    }

    /** 常量时间比较，避免时序侧信道。 */
    public static boolean matches(String expected, String actual) {
        if (expected == null || actual == null) {
            return false;
        }
        byte[] left = expected.toLowerCase(Locale.ROOT).getBytes(StandardCharsets.UTF_8);
        byte[] right = actual.trim().toLowerCase(Locale.ROOT).getBytes(StandardCharsets.UTF_8);
        return MessageDigest.isEqual(left, right);
    }
}
