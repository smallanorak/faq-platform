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
 * <pre>appId + "\n" + method + "\n" + path + "\n" + timestamp + "\n" + nonce + "\n" + body</pre>
 * 使用 HMAC-SHA256，输出小写十六进制。
 * <p>method 与 path 参与签名，是为了堵住"同一签名在接口之间串用"：只签 body 时，
 * 空 body 的请求可以把针对 A 端点的签名原样发给 B 端点，nonce 只保证不重复、不保证不跨端点。
 * path 取原始 request URI（不含查询串），不做尾部斜杠归一化——归一化会让
 * {@code /x} 与 {@code /x/} 共用一个签名，等于又开了个口子。</p>
 */
public final class SignatureVerifier {

    private static final String ALGORITHM = "HmacSHA256";

    private SignatureVerifier() {
    }

    public static String sign(String secret, String appId, String method, String path,
                              String timestamp, String nonce, String body) {
        String content = appId + "\n"
                + (method == null ? "" : method) + "\n"
                + (path == null ? "" : path) + "\n"
                + timestamp + "\n"
                + nonce + "\n"
                + (body == null ? "" : body);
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
