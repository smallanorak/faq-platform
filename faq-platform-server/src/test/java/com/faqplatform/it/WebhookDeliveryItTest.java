package com.faqplatform.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.faqplatform.admin.webhook.WebhookService;
import com.sun.net.httpserver.HttpServer;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * 链路一：WebHook 从入队到投递落库。
 *
 * <p>验证的不只是"发出去了"，而是三件线上真会出问题的事：
 * 报文与签名可被对端复算、失败后状态与尝试次数正确、手工重投能让同一条记录再次成功。</p>
 */
@EnabledIf("com.faqplatform.it.ItDatabase#available")
class WebhookDeliveryItTest extends MySqlItBase {

    private static final String SECRET = "it-webhook-secret-0123456789";

    @Autowired
    private WebhookService webhooks;

    @Test
    void deliversSignedPayloadThenRetrySucceeds() throws Exception {
        AtomicInteger responseCode = new AtomicInteger(500);
        AtomicReference<String> body = new AtomicReference<>();
        AtomicReference<String> signature = new AtomicReference<>();
        AtomicReference<String> timestamp = new AtomicReference<>();
        AtomicReference<String> delivery = new AtomicReference<>();

        HttpServer receiver = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        receiver.createContext("/hook", exchange -> {
            body.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            signature.set(exchange.getRequestHeaders().getFirst("X-FAQ-Signature"));
            timestamp.set(exchange.getRequestHeaders().getFirst("X-FAQ-Timestamp"));
            delivery.set(exchange.getRequestHeaders().getFirst("X-FAQ-Delivery"));
            exchange.sendResponseHeaders(responseCode.get(), -1);
            exchange.close();
        });
        receiver.start();
        try {
            String url = "http://127.0.0.1:" + receiver.getAddress().getPort() + "/hook";
            Long hookId = webhooks.create(TENANT_A, url, SECRET, "faq.published", true, "it", "it-test");
            webhooks.publish(TENANT_A, "faq.published", Map.of("faqId", 42));

            assertTrue(webhooks.deliverDue() >= 1, "本轮应处理到刚入队的投递");

            Map<String, Object> failed = jdbc.queryForMap(
                    "SELECT id, status, attempts, response_code FROM webhook_delivery "
                            + "WHERE tenant_id = ? AND webhook_id = ? ORDER BY id DESC LIMIT 1",
                    TENANT_A,
                    hookId);
            long deliveryId = ((Number) failed.get("id")).longValue();
            assertEquals("PENDING", failed.get("status"));
            assertEquals(1, ((Number) failed.get("attempts")).intValue());
            assertEquals(500, ((Number) failed.get("response_code")).intValue());

            assertNotNull(body.get(), "对端应收到报文");
            assertEquals(
                    "sha256=" + hmac(SECRET, timestamp.get() + "." + body.get()), signature.get(), "对端应能用同一密钥复算出签名");
            assertEquals(String.valueOf(deliveryId), delivery.get(), "X-FAQ-Delivery 应等于投递记录 ID");

            responseCode.set(200);
            webhooks.retry(TENANT_A, hookId, deliveryId, "it-test");
            assertTrue(webhooks.deliverDue() >= 1);

            Map<String, Object> ok = jdbc.queryForMap(
                    "SELECT status, attempts, response_code FROM webhook_delivery WHERE id = ?", deliveryId);
            assertEquals("SUCCESS", ok.get("status"));
            assertEquals(1, ((Number) ok.get("attempts")).intValue(), "重投应把尝试次数重置后重新计数");
            assertEquals(200, ((Number) ok.get("response_code")).intValue());
        } finally {
            receiver.stop(0);
        }
    }

    private static String hmac(String secret, String content) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return HexFormat.of().formatHex(mac.doFinal(content.getBytes(StandardCharsets.UTF_8)));
    }
}
