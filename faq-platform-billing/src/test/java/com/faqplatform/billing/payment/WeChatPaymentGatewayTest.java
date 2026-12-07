package com.faqplatform.billing.payment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.faqplatform.billing.service.PaymentChannelConfigService;
import com.faqplatform.core.crypto.SecretCipher;
import com.faqplatform.core.spi.PaymentGateway;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/** 微信 v3：本地下单/查单、回调解密验签、未配置时的边界。 */
class WeChatPaymentGatewayTest {

    private static final String API_V3_KEY = "01234567890123456789012345678901";

    private final ObjectMapper mapper = new ObjectMapper();

    private HttpServer server;
    private JdbcTemplate jdbc;
    private PaymentChannelConfigService configs;
    private WeChatPaymentGateway gateway;
    private KeyPair platformPair;
    private KeyPair merchantPair;

    @BeforeEach
    void setUp() throws Exception {
        platformPair = KeyPairGenerator.getInstance("RSA").generateKeyPair();
        merchantPair = KeyPairGenerator.getInstance("RSA").generateKeyPair();
        Path privateFile = pem("PRIVATE KEY", merchantPair.getPrivate().getEncoded());
        Path platformFile = pem("PUBLIC KEY", platformPair.getPublic().getEncoded());

        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v3/pay/transactions/native", exchange -> {
            String requestBody = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            boolean signed =
                    exchange.getRequestHeaders().getFirst("Authorization").startsWith("WECHATPAY2-SHA256-RSA2048");
            String response = signed && requestBody.contains("\"out_trade_no\":\"P1\"")
                    ? "{\"code_url\":\"weixin://wxpay/bizpayurl?pr=test\"}"
                    : "{\"code\":\"FAIL\"}";
            byte[] bytes = response.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(signed ? 200 : 401, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.createContext("/v3/pay/transactions/out-trade-no/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            String response = path.endsWith("/closed")
                    ? "{\"trade_state\":\"CLOSED\"}"
                    : path.endsWith("/pending")
                            ? "{\"trade_state\":\"NOTPAY\"}"
                            : "{\"trade_state\":\"SUCCESS\",\"transaction_id\":\"WX-T1\",\"amount\":{\"total\":1000}}";
            byte[] bytes = response.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.createContext("/v3/refund/domestic/refunds/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            String lower = path.toLowerCase();
            String response = lower.endsWith("-abnormal")
                    ? "{\"status\":\"ABNORMAL\",\"refund_id\":\"WX-R2\"}"
                    : lower.endsWith("-closed")
                            ? "{\"status\":\"CLOSED\",\"refund_id\":\"WX-R3\"}"
                            : "{\"status\":\"SUCCESS\",\"refund_id\":\"WX-R1\"}";
            byte[] bytes = response.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();

        DriverManagerDataSource ds = new DriverManagerDataSource(
                "jdbc:h2:mem:wx" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
        jdbc = new JdbcTemplate(ds);
        jdbc.execute("CREATE TABLE payment_channel_config (id BIGINT AUTO_INCREMENT PRIMARY KEY, channel VARCHAR(16), "
                + "env VARCHAR(16), merchant_id VARCHAR(64), app_id VARCHAR(64), notify_url VARCHAR(255), "
                + "gateway_url VARCHAR(255), api_key_enc VARCHAR(512), cert_path VARCHAR(255), serial_no VARCHAR(64), "
                + "private_key_path VARCHAR(255), platform_cert_path VARCHAR(255), enabled TINYINT DEFAULT 0, "
                + "remark VARCHAR(255), created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP, "
                + "updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP, created_by BIGINT, updated_by BIGINT, "
                + "deleted TINYINT DEFAULT 0, UNIQUE (channel, env))");
        configs = new PaymentChannelConfigService(
                jdbc, SecretCipher.fromHex("cd".repeat(32)).orElseThrow(), "SANDBOX");
        configs.save(
                new PaymentChannelConfigService.SaveCommand(
                        "WECHAT",
                        "SANDBOX",
                        "1900000109",
                        "wx-app",
                        "https://console.example.com/api/v1/pay/notify/WECHAT",
                        "http://127.0.0.1:" + server.getAddress().getPort(),
                        API_V3_KEY,
                        null,
                        "SERIAL-1",
                        privateFile.toString(),
                        platformFile.toString(),
                        true,
                        "沙箱"),
                1L);
        gateway = new WeChatPaymentGateway(configs);
    }

    @AfterEach
    void tearDown() {
        server.stop(0);
    }

    @Test
    void createsNativeOrder() {
        PaymentGateway.CreateResult result =
                gateway.create(new PaymentGateway.CreateRequest("P1", 1000L, "充值 10 元", null));

        assertThat(result.payUrl()).isEqualTo("weixin://wxpay/bizpayurl?pr=test");
        assertThat(gateway.available()).isTrue();
    }

    @Test
    void mapsTradeStates() {
        assertThat(gateway.query("P1").state()).isEqualTo("PAID");
        assertThat(gateway.query("P1").amountCent()).isEqualTo(1000L);
        assertThat(gateway.query("pending").state()).isEqualTo("PENDING");
        assertThat(gateway.query("closed").state()).isEqualTo("CLOSED");
    }

    @Test
    void mapsRefundQueryStatesWithoutAutoReleasingAbnormalRefunds() {
        assertThat(gateway.queryRefund(new PaymentGateway.RefundQueryRequest("P1", "R-OK"))
                        .state())
                .isEqualTo("SUCCESS");
        assertThat(gateway.queryRefund(new PaymentGateway.RefundQueryRequest("P1", "R-CLOSED"))
                        .state())
                .isEqualTo("FAILED");
        assertThat(gateway.queryRefund(new PaymentGateway.RefundQueryRequest("P1", "R-ABNORMAL"))
                        .state())
                .isEqualTo("UNKNOWN");
    }

    @Test
    void verifiesAndDecryptsNotify() throws Exception {
        String plain = "{\"out_trade_no\":\"P1\",\"transaction_id\":\"WX-T1\",\"trade_state\":\"SUCCESS\","
                + "\"amount\":{\"total\":1000}}";
        String nonce = "123456789012";
        Map<String, Object> resource = new LinkedHashMap<>();
        resource.put("algorithm", "AEAD_AES_256_GCM");
        resource.put("ciphertext", encrypt(plain, nonce, "transaction"));
        resource.put("nonce", nonce);
        resource.put("associated_data", "transaction");
        String body = mapper.writeValueAsString(Map.of("event_type", "TRANSACTION.SUCCESS", "resource", resource));

        String timestamp = "1700000000";
        String headerNonce = "nonce-1";
        String signature =
                ChannelCrypto.sign(timestamp + "\n" + headerNonce + "\n" + body + "\n", platformPair.getPrivate());
        PaymentGateway.NotifyResult result = gateway.verifyNotify(
                Map.of(
                        "wechatpay-timestamp",
                        timestamp,
                        "wechatpay-nonce",
                        headerNonce,
                        "wechatpay-signature",
                        signature),
                body);

        assertThat(result.verified()).isTrue();
        assertThat(result.paid()).isTrue();
        assertThat(result.outTradeNo()).isEqualTo("P1");
        assertThat(result.amountCent()).isEqualTo(1000L);
    }

    @Test
    void rejectsTamperedNotify() {
        PaymentGateway.NotifyResult result = gateway.verifyNotify(
                Map.of("wechatpay-timestamp", "1", "wechatpay-nonce", "n", "wechatpay-signature", "bad"), "{}");

        assertThat(result.verified()).isFalse();
    }

    @Test
    void unavailableWhenNoConfig() {
        jdbc.update("UPDATE payment_channel_config SET deleted = 1");
        WeChatPaymentGateway bare = new WeChatPaymentGateway(configs);

        assertThat(bare.available()).isFalse();
        assertThatThrownBy(() -> bare.query("P1")).hasMessageContaining("未配置或未启用");
        assertThat(bare.verifyNotify(Map.of(), "{}").verified()).isFalse();
    }

    private static String encrypt(String plain, String nonce, String aad) throws Exception {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(
                Cipher.ENCRYPT_MODE,
                new SecretKeySpec(API_V3_KEY.getBytes(StandardCharsets.UTF_8), "AES"),
                new GCMParameterSpec(128, nonce.getBytes(StandardCharsets.UTF_8)));
        cipher.updateAAD(aad.getBytes(StandardCharsets.UTF_8));
        return Base64.getEncoder().encodeToString(cipher.doFinal(plain.getBytes(StandardCharsets.UTF_8)));
    }

    private static Path pem(String type, byte[] der) throws Exception {
        Path file = Files.createTempFile("wx-key", ".pem");
        String body = Base64.getMimeEncoder(64, new byte[] {'\n'}).encodeToString(der);
        Files.writeString(file, "-----BEGIN " + type + "-----\n" + body + "\n-----END " + type + "-----\n");
        file.toFile().deleteOnExit();
        return file;
    }
}
