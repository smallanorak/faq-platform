package com.faqplatform.billing.payment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.faqplatform.billing.service.PaymentChannelConfigService;
import com.faqplatform.core.crypto.SecretCipher;
import com.faqplatform.core.spi.PaymentGateway;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/** 支付宝电脑网站支付：跳转地址签名、查单映射、异步通知验签。 */
class AlipayPaymentGatewayTest {

    private HttpServer server;
    private JdbcTemplate jdbc;
    private AlipayPaymentGateway gateway;
    private KeyPair merchantPair;
    private KeyPair platformPair;

    @BeforeEach
    void setUp() throws Exception {
        merchantPair = KeyPairGenerator.getInstance("RSA").generateKeyPair();
        platformPair = KeyPairGenerator.getInstance("RSA").generateKeyPair();
        Path privateFile = pem("PRIVATE KEY", merchantPair.getPrivate().getEncoded());
        Path platformFile = pem("PUBLIC KEY", platformPair.getPublic().getEncoded());

        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/gateway.do", exchange -> {
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            String response = body.contains("FAIL")
                    ? "{\"alipay_trade_query_response\":{\"code\":\"40004\",\"sub_msg\":\"交易不存在\"}}"
                    : "{\"alipay_trade_query_response\":{\"code\":\"10000\",\"trade_status\":\"TRADE_SUCCESS\","
                            + "\"trade_no\":\"ALI-T1\",\"total_amount\":\"10.00\"}}";
            byte[] bytes = response.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();

        DriverManagerDataSource ds = new DriverManagerDataSource(
                "jdbc:h2:mem:ali" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
        jdbc = new JdbcTemplate(ds);
        jdbc.execute("CREATE TABLE payment_channel_config (id BIGINT AUTO_INCREMENT PRIMARY KEY, channel VARCHAR(16), "
                + "env VARCHAR(16), merchant_id VARCHAR(64), app_id VARCHAR(64), notify_url VARCHAR(255), "
                + "gateway_url VARCHAR(255), api_key_enc VARCHAR(512), cert_path VARCHAR(255), serial_no VARCHAR(64), "
                + "private_key_path VARCHAR(255), platform_cert_path VARCHAR(255), enabled TINYINT DEFAULT 0, "
                + "remark VARCHAR(255), created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP, "
                + "updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP, created_by BIGINT, updated_by BIGINT, "
                + "deleted TINYINT DEFAULT 0, UNIQUE (channel, env))");
        PaymentChannelConfigService configs = new PaymentChannelConfigService(
                jdbc, SecretCipher.fromHex("ef".repeat(32)).orElseThrow(), "SANDBOX");
        configs.save(
                new PaymentChannelConfigService.SaveCommand(
                        "ALIPAY",
                        "SANDBOX",
                        "2088000000000000",
                        "2021000000000000",
                        "https://console.example.com/api/v1/pay/notify/ALIPAY",
                        "http://127.0.0.1:" + server.getAddress().getPort() + "/gateway.do",
                        null,
                        null,
                        null,
                        privateFile.toString(),
                        platformFile.toString(),
                        true,
                        "沙箱"),
                1L);
        gateway = new AlipayPaymentGateway(configs);
    }

    @AfterEach
    void tearDown() {
        server.stop(0);
    }

    @Test
    void buildsSignedPagePayUrl() throws Exception {
        PaymentGateway.CreateResult result =
                gateway.create(new PaymentGateway.CreateRequest("P1", 990L, "BASIC 套餐", null));

        Map<String, String> params =
                parse(result.payUrl().substring(result.payUrl().indexOf('?') + 1));
        String sign = params.remove("sign");
        assertThat(params.get("app_id")).isEqualTo("2021000000000000");
        assertThat(params.get("method")).isEqualTo("alipay.trade.page.pay");
        assertThat(params.get("biz_content")).contains("\"total_amount\":\"9.90\"");
        assertThat(ChannelCrypto.verify(AlipayPaymentGateway.content(params), sign, merchantPair.getPublic()))
                .isTrue();
        assertThat(gateway.available()).isTrue();
    }

    @Test
    void mapsQueryStatus() {
        assertThat(gateway.query("P1").state()).isEqualTo("PAID");
        assertThat(gateway.query("P1").amountCent()).isEqualTo(1000L);
        assertThat(gateway.query("FAIL").state()).isEqualTo("UNKNOWN");
    }

    @Test
    void verifiesFormNotify() {
        Map<String, String> params = new LinkedHashMap<>();
        params.put("out_trade_no", "P1");
        params.put("trade_no", "ALI-T1");
        params.put("trade_status", "TRADE_SUCCESS");
        params.put("total_amount", "10.00");
        params.put("sign_type", "RSA2");
        String sign = ChannelCrypto.sign(AlipayPaymentGateway.content(params), platformPair.getPrivate());
        params.put("sign", sign);

        PaymentGateway.NotifyResult result = gateway.verifyNotify(Map.of(), form(params));

        assertThat(result.verified()).isTrue();
        assertThat(result.paid()).isTrue();
        assertThat(result.outTradeNo()).isEqualTo("P1");
        assertThat(gateway.verifyNotify(Map.of(), form(params).replace("TRADE_SUCCESS", "WAIT_BUYER_PAY"))
                        .paid())
                .isFalse();
    }

    @Test
    void unavailableWhenNoConfig() {
        jdbc.update("UPDATE payment_channel_config SET enabled = 0");
        AlipayPaymentGateway bare = new AlipayPaymentGateway(new PaymentChannelConfigService(
                jdbc, SecretCipher.fromHex("ef".repeat(32)).orElseThrow(), "SANDBOX"));

        assertThat(bare.available()).isFalse();
        assertThatThrownBy(() -> bare.query("P1")).hasMessageContaining("未配置或未启用");
        assertThat(bare.verifyNotify(Map.of(), "a=1").verified()).isFalse();
    }

    /** 通知体模拟支付宝表单：值按 UTF-8 编码，sign 放最后。 */
    private static String form(Map<String, String> params) {
        return params.entrySet().stream()
                .map(e -> encode(e.getKey()) + "=" + encode(e.getValue()))
                .collect(Collectors.joining("&"));
    }

    private static Map<String, String> parse(String query) {
        Map<String, String> params = new LinkedHashMap<>();
        for (String pair : query.split("&")) {
            int idx = pair.indexOf('=');
            params.put(decode(pair.substring(0, idx)), decode(pair.substring(idx + 1)));
        }
        return params;
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private static String decode(String value) {
        return URLDecoder.decode(value, StandardCharsets.UTF_8);
    }

    private static Path pem(String type, byte[] der) throws Exception {
        Path file = Files.createTempFile("ali-key", ".pem");
        String body = Base64.getMimeEncoder(64, new byte[] {'\n'}).encodeToString(der);
        Files.writeString(file, "-----BEGIN " + type + "-----\n" + body + "\n-----END " + type + "-----\n");
        file.toFile().deleteOnExit();
        return file;
    }
}
