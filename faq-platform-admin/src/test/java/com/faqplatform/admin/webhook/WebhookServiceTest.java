package com.faqplatform.admin.webhook;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.faqplatform.core.crypto.SecretCipher;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ScriptUtils;

/**
 * WebHook：订阅校验、事件匹配与入队、投递成功 / 失败重试、密钥掩码。
 */
class WebhookServiceTest {

    private JdbcTemplate jdbc;
    private WebhookService service;
    private HttpServer server;
    private final List<Map<String, String>> calls = new CopyOnWriteArrayList<>();
    private final List<String> bodies = new CopyOnWriteArrayList<>();

    @BeforeEach
    void setUp() throws Exception {
        DriverManagerDataSource dataSource = new DriverManagerDataSource(
                "jdbc:h2:mem:webhook-" + System.nanoTime() + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
        this.jdbc = new JdbcTemplate(dataSource);
        try (Connection connection = dataSource.getConnection()) {
            ScriptUtils.executeSqlScript(connection, new ClassPathResource("schema-h2.sql"));
        }
        this.service = new WebhookService(jdbc, new ObjectMapper(), event -> {}, 3, 3, cipher());

        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/hook", exchange -> {
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            bodies.add(body);
            Map<String, String> headers = new java.util.HashMap<>();
            headers.put("X-FAQ-Event", exchange.getRequestHeaders().getFirst("X-FAQ-Event"));
            headers.put("X-FAQ-Timestamp", exchange.getRequestHeaders().getFirst("X-FAQ-Timestamp"));
            headers.put("X-FAQ-Signature", exchange.getRequestHeaders().getFirst("X-FAQ-Signature"));
            headers.put("X-FAQ-Delivery", exchange.getRequestHeaders().getFirst("X-FAQ-Delivery"));
            calls.add(headers);
            byte[] ok = "ok".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, ok.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(ok);
            }
        });
        server.start();
    }

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop(0);
        }
    }

    private String url() {
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/hook";
    }

    @Test
    void rejectsBadUrlSecretAndUnknownEvent() {
        assertEquals(
                "PARAM400",
                assertThrows(
                                com.faqplatform.core.exception.BizException.class,
                                () -> service.create(1L, "ftp://x/hook", "0123456789abcdef", "*", true, null, "admin"))
                        .errorCode()
                        .code());
        assertEquals(
                "PARAM400",
                assertThrows(
                                com.faqplatform.core.exception.BizException.class,
                                () -> service.create(1L, url(), "short", "*", true, null, "admin"))
                        .errorCode()
                        .code());
        assertEquals(
                "PARAM400",
                assertThrows(
                                com.faqplatform.core.exception.BizException.class,
                                () -> service.create(1L, url(), "0123456789abcdef", "faq.nope", true, null, "admin"))
                        .errorCode()
                        .code());
    }

    @Test
    void eventMatchingSupportsWildcardAndParent() {
        assertTrue(WebhookService.matches("*", "faq.published"));
        assertTrue(WebhookService.matches("faq.published,feedback", "feedback.negative"), "父级订阅应覆盖子事件");
        assertTrue(WebhookService.matches("faq.*", "faq.deleted"));
        assertFalse(WebhookService.matches("faq.published", "faq.deleted"));
        assertFalse(WebhookService.matches("feedback", "faq.published"));
    }

    @Test
    void signatureIsHexHmacOverTimestampAndBody() {
        String sig = WebhookService.sign("0123456789abcdef", "{\"a\":1}", 100L);
        assertEquals(64, sig.length());
        assertEquals(sig, WebhookService.sign("0123456789abcdef", "{\"a\":1}", 100L));
        assertFalse(sig.equals(WebhookService.sign("0123456789abcdef", "{\"a\":1}", 101L)), "时间戳参与签名");
    }

    @Test
    void publishEnqueuesOnlyForMatchingHooks() {
        service.create(1L, url(), "0123456789abcdef", "faq.published", true, null, "admin");
        service.create(1L, url(), "0123456789abcdef", "feedback", true, null, "admin");

        service.publish(1L, "faq.published", Map.of("faqId", 5L));
        assertEquals(1, countDeliveries());

        service.publish(1L, "faq.created", Map.of("faqId", 6L));
        assertEquals(1, countDeliveries(), "未订阅的事件不入队");

        service.publish(2L, "faq.published", Map.of("faqId", 5L));
        assertEquals(1, countDeliveries(), "事件只投给同租户的订阅");
    }

    @Test
    void deliverDueMarksSuccessAndSignsBody() {
        Long id = service.create(1L, url(), "0123456789abcdef", "*", true, null, "admin");
        service.publish(1L, "faq.published", Map.of("faqId", 5L));

        assertEquals(1, service.deliverDue());
        assertEquals(1, calls.size(), "一次成功只发一次");
        String body = bodies.get(0);
        Map<String, String> headers = calls.get(0);
        assertEquals("faq.published", headers.get("X-FAQ-Event"));
        assertTrue(body.contains("\"event\":\"faq.published\""));
        String expected = "sha256="
                + WebhookService.sign("0123456789abcdef", body, Long.parseLong(headers.get("X-FAQ-Timestamp")));
        assertEquals(expected, headers.get("X-FAQ-Signature"), "签名必须覆盖实际报文与时间戳");
        assertNotNull(headers.get("X-FAQ-Delivery"));

        Map<String, Object> row =
                jdbc.queryForMap("SELECT status, attempts FROM webhook_delivery WHERE webhook_id = ?", id);
        assertEquals("SUCCESS", row.get("status"));
        assertEquals(1, ((Number) row.get("attempts")).intValue());
    }

    @Test
    void skipsRecordClaimedByAnotherInstance() {
        Long hookId = service.create(1L, url(), "0123456789abcdef", "*", true, null, "admin");
        service.publish(1L, "faq.published", Map.of("faqId", 5L));
        // 另一个实例已经抢走并正在发 HTTP
        jdbc.update(
                "UPDATE webhook_delivery SET status = 'SENDING', locked_at = CURRENT_TIMESTAMP, "
                        + "attempts = 1 WHERE webhook_id = ?",
                hookId);

        assertEquals(0, service.deliverDue(), "被占用的记录不属于本轮");
        assertEquals(0, calls.size(), "不能再发一次");
    }

    @Test
    void reclaimsStaleClaimFromCrashedInstance() {
        Long hookId = service.create(1L, url(), "0123456789abcdef", "*", true, null, "admin");
        service.publish(1L, "faq.published", Map.of("faqId", 5L));
        // 持有者崩溃：停在 SENDING，locked_at 已超出租约
        jdbc.update(
                "UPDATE webhook_delivery SET status = 'SENDING', locked_at = ?, attempts = 1 " + "WHERE webhook_id = ?",
                Timestamp.from(Instant.now().minusSeconds(600)),
                hookId);

        assertEquals(1, service.deliverDue(), "过期占用应被回收后重新投递");
        assertEquals(1, calls.size());
        Map<String, Object> row = jdbc.queryForMap(
                "SELECT status, attempts, locked_at FROM webhook_delivery WHERE webhook_id = ?", hookId);
        assertEquals("SUCCESS", row.get("status"));
        assertEquals(2, ((Number) row.get("attempts")).intValue(), "回收不清零尝试次数，避免崩溃无限重试");
        assertNull(row.get("locked_at"), "终态必须释放占用");
    }

    @Test
    void concurrentDeliverySendsExactlyOnce() throws Exception {
        service.create(1L, url(), "0123456789abcdef", "*", true, null, "admin");
        service.publish(1L, "faq.published", Map.of("faqId", 5L));

        WebhookService other = new WebhookService(jdbc, new ObjectMapper(), event -> {}, 3, 3, cipher());
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CyclicBarrier barrier = new CyclicBarrier(2);
        try {
            List<Future<Integer>> futures = new ArrayList<>();
            for (WebhookService candidate : List.of(service, other)) {
                futures.add(pool.submit(() -> {
                    barrier.await();
                    return candidate.deliverDue();
                }));
            }
            int handled = 0;
            for (Future<Integer> future : futures) {
                handled += future.get(10, TimeUnit.SECONDS);
            }
            assertEquals(1, handled, "两个实例合计只应处理一条");
        } finally {
            pool.shutdownNow();
        }
        assertEquals(1, calls.size(), "对方只应收到一次 HTTP");
    }

    @Test
    void retryRejectsRecordBeingDelivered() {
        Long hookId = service.create(1L, url(), "0123456789abcdef", "*", true, null, "admin");
        service.publish(1L, "faq.published", Map.of("faqId", 5L));
        Long deliveryId =
                jdbc.queryForObject("SELECT id FROM webhook_delivery WHERE webhook_id = ?", Long.class, hookId);
        jdbc.update(
                "UPDATE webhook_delivery SET status = 'SENDING', locked_at = CURRENT_TIMESTAMP " + "WHERE id = ?",
                deliveryId);

        assertEquals(
                "FAQ409S",
                assertThrows(
                                com.faqplatform.core.exception.BizException.class,
                                () -> service.retry(1L, hookId, deliveryId, "admin"))
                        .errorCode()
                        .code(),
                "正在投递的记录不能改状态，否则会和持有者的回写打架");
    }

    @Test
    void failureSchedulesRetryThenFailsAtMaxAttempts() {
        WebhookService strict = new WebhookService(jdbc, new ObjectMapper(), event -> {}, 1, 2, cipher());
        Long id = strict.create(1L, "http://127.0.0.1:1/hook", "0123456789abcdef", "*", true, null, "admin");
        strict.publish(1L, "faq.published", Map.of("faqId", 5L));

        assertEquals(1, strict.deliverDue());
        Map<String, Object> row = jdbc.queryForMap(
                "SELECT status, attempts, last_error FROM webhook_delivery " + "WHERE webhook_id = ?", id);
        assertEquals("FAILED", row.get("status"), "达到最大次数后不再重试");
        assertEquals(1, ((Number) row.get("attempts")).intValue());
        assertNotNull(row.get("last_error"));
    }

    @Test
    void retryKeepsPendingBeforeMaxAttempts() {
        service.create(1L, "http://127.0.0.1:1/hook", "0123456789abcdef", "*", true, null, "admin");
        service.publish(1L, "faq.published", Map.of("faqId", 5L));

        assertEquals(1, service.deliverDue());
        Map<String, Object> row = jdbc.queryForMap("SELECT status, attempts FROM webhook_delivery");
        assertEquals("PENDING", row.get("status"));
        assertEquals(1, ((Number) row.get("attempts")).intValue());
    }

    @Test
    void listMasksSecretAndDeliveriesFilterByStatus() {
        Long id = service.create(1L, url(), "0123456789abcdef", "*", true, "备注", "admin");
        service.publish(1L, "faq.published", Map.of("faqId", 5L));
        service.deliverDue();

        WebhookService.WebhookView view = service.list(1L).get(0);
        assertEquals("0123****cdef", view.secretMasked());
        assertFalse(view.secretMasked().contains("456789"), "掩码不能泄露中段");

        assertEquals(1, service.deliveries(1L, id, "SUCCESS", 1, 20).total());
        assertEquals(0, service.deliveries(1L, id, "FAILED", 1, 20).total());
        assertThrows(com.faqplatform.core.exception.BizException.class, () -> service.deliveries(1L, id, "BAD", 1, 20));
    }

    @Test
    void updateAndDeleteAreTenantScoped() {
        Long id = service.create(1L, url(), "0123456789abcdef", "*", true, null, "admin");
        assertThrows(
                com.faqplatform.core.exception.BizException.class,
                () -> service.update(2L, id, null, null, null, false, null, "admin"),
                "跨租户不可改");
        service.update(1L, id, null, null, "faq.published", false, null, "admin");
        WebhookService.WebhookView view = service.list(1L).get(0);
        assertEquals("faq.published", view.events());
        assertFalse(view.enabled());

        service.delete(1L, id, "admin");
        assertEquals(0, service.list(1L).size(), "软删后列表不可见");
    }

    private static SecretCipher cipher() {
        return SecretCipher.fromHex("00112233445566778899aabbccddeeff00112233445566778899aabbccddeeff")
                .orElseThrow();
    }

    @Test
    void secretIsEncryptedInStorageButStillSignsPlaintext() {
        Long id = service.create(1L, url(), "0123456789abcdef", "*", true, null, "admin");
        String stored = jdbc.queryForObject("SELECT secret FROM tenant_webhook WHERE id = ?", String.class, id);
        assertTrue(stored.startsWith(SecretCipher.PREFIX), "入库必须是密文");
        assertFalse(stored.contains("0123456789abcdef"), "库里不能出现明文片段");

        service.publish(1L, "faq.published", Map.of("faqId", 7L));
        assertEquals(1, service.deliverDue());
        String body = bodies.get(0);
        Map<String, String> headers = calls.get(0);
        String expected = "sha256="
                + WebhookService.sign("0123456789abcdef", body, Long.parseLong(headers.get("X-FAQ-Timestamp")));
        assertEquals(expected, headers.get("X-FAQ-Signature"), "解密后必须用原明文签名");

        assertEquals("0123****cdef", service.list(1L).get(0).secretMasked());
    }

    private int countDeliveries() {
        Integer n = jdbc.queryForObject("SELECT COUNT(1) FROM webhook_delivery", Integer.class);
        return n == null ? 0 : n;
    }

    @Test
    void manualRetryResetsFailedRecordInPlace() {
        WebhookService strict = new WebhookService(jdbc, new ObjectMapper(), event -> {}, 1, 2, cipher());
        Long hookId = strict.create(1L, "http://127.0.0.1:1/hook", "0123456789abcdef", "*", true, null, "admin");
        strict.publish(1L, "faq.published", Map.of("faqId", 5L));
        strict.deliverDue();

        Map<String, Object> failed =
                jdbc.queryForMap("SELECT id, status FROM webhook_delivery WHERE webhook_id = ?", hookId);
        assertEquals("FAILED", failed.get("status"));
        Long deliveryId = ((Number) failed.get("id")).longValue();

        WebhookService.DeliveryView view = strict.retry(1L, hookId, deliveryId, "admin");
        assertEquals("PENDING", view.status());
        assertEquals(0, view.attempts());
        assertEquals(deliveryId, view.id(), "重投必须复用同一条记录，X-FAQ-Delivery 才能保持稳定");

        Map<String, Object> row = jdbc.queryForMap(
                "SELECT status, attempts, last_error, response_code " + "FROM webhook_delivery WHERE id = ?",
                deliveryId);
        assertEquals("PENDING", row.get("status"));
        assertEquals(0, ((Number) row.get("attempts")).intValue());
        assertNull(row.get("last_error"), "重投后要清掉上一次的失败原因");
        assertNull(row.get("response_code"));
    }

    @Test
    void retryRejectsSuccessfulAndForeignRecords() {
        Long hookId = service.create(1L, url(), "0123456789abcdef", "*", true, null, "admin");
        service.publish(1L, "faq.published", Map.of("faqId", 5L));
        service.deliverDue();
        Long deliveryId =
                jdbc.queryForObject("SELECT id FROM webhook_delivery WHERE webhook_id = ?", Long.class, hookId);

        assertEquals(
                "FAQ409S",
                assertThrows(
                                com.faqplatform.core.exception.BizException.class,
                                () -> service.retry(1L, hookId, deliveryId, "admin"))
                        .errorCode()
                        .code(),
                "已成功的记录不该重投");
        assertEquals(
                "NOTFOUND404",
                assertThrows(
                                com.faqplatform.core.exception.BizException.class,
                                () -> service.retry(2L, hookId, deliveryId, "admin"))
                        .errorCode()
                        .code(),
                "跨租户不可重投");
        assertEquals(
                "NOTFOUND404",
                assertThrows(
                                com.faqplatform.core.exception.BizException.class,
                                () -> service.retry(1L, hookId, 999_999L, "admin"))
                        .errorCode()
                        .code(),
                "记录必须属于该订阅");
    }
}
