package com.faqplatform.billing.payment;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.util.Base64;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;

/** 支付报文签名、验签与微信回调解密的最小闭环。 */
class ChannelCryptoTest {

    @Test
    void signsAndVerifiesWithPemKeys() throws Exception {
        KeyPair pair = KeyPairGenerator.getInstance("RSA").generateKeyPair();
        Path privateFile = pem("PRIVATE KEY", pair.getPrivate().getEncoded());
        Path publicFile = pem("PUBLIC KEY", pair.getPublic().getEncoded());

        String data = "POST\n/v3/pay/transactions/native\n1700000000\nabc\n{\"a\":1}\n";
        String signature = ChannelCrypto.sign(data, ChannelCrypto.readPrivateKey(privateFile.toString()));

        assertThat(ChannelCrypto.verify(data, signature, ChannelCrypto.readPublicKey(publicFile.toString())))
                .isTrue();
        assertThat(ChannelCrypto.verify(
                        data + "tampered", signature, ChannelCrypto.readPublicKey(publicFile.toString())))
                .isFalse();
    }

    @Test
    void decryptsWeChatResource() throws Exception {
        String key = "01234567890123456789012345678901";
        String nonce = "123456789012";
        String plain = "{\"out_trade_no\":\"P1\",\"trade_state\":\"SUCCESS\"}";
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(
                Cipher.ENCRYPT_MODE,
                new SecretKeySpec(key.getBytes(StandardCharsets.UTF_8), "AES"),
                new GCMParameterSpec(128, nonce.getBytes(StandardCharsets.UTF_8)));
        cipher.updateAAD("transaction".getBytes(StandardCharsets.UTF_8));
        String encrypted = Base64.getEncoder().encodeToString(cipher.doFinal(plain.getBytes(StandardCharsets.UTF_8)));

        assertThat(ChannelCrypto.decryptGcm(key, nonce, "transaction", encrypted))
                .isEqualTo(plain);
    }

    private static Path pem(String type, byte[] der) throws Exception {
        Path file = Files.createTempFile("pay-key", ".pem");
        String body = Base64.getMimeEncoder(64, new byte[] {'\n'}).encodeToString(der);
        Files.writeString(file, "-----BEGIN " + type + "-----\n" + body + "\n-----END " + type + "-----\n");
        file.toFile().deleteOnExit();
        return file;
    }
}
