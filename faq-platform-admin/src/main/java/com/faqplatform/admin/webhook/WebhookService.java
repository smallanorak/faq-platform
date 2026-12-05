package com.faqplatform.admin.webhook;

import com.faqplatform.core.crypto.SecretCipher;
import com.faqplatform.core.event.FaqAuditEvent;
import com.faqplatform.core.exception.BizException;
import com.faqplatform.core.exception.ErrorCode;
import com.faqplatform.core.web.Limits;
import com.faqplatform.core.web.PageResult;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;

/**
 * WebHook 订阅与投递。
 *
 * <p>投递不发生在业务事务里：事件先在 {@code webhook_delivery} 落一行 PENDING，
 * 再由 {@link WebhookDeliveryJob} 按 {@code next_retry_at} 扫描发送。
 * 这样业务回滚不会产生幽灵投递，HTTP 失败也不会丢事件，重试只是改这一行的尝试次数。</p>
 *
 * <p>多副本安全靠「抢占」而不是「选举」：发送前用条件更新把 PENDING 改成 SENDING，
 * 只有受影响行数为 1 的实例真的发 HTTP。持有者崩溃时记录会停在 SENDING，
 * 调度任务按 {@code locked_at} 的租约把它回收成 PENDING，避免这条事件永久卡死。</p>
 *
 * <p>签名密钥与接入凭据共用一把主密钥（{@code faq.openapi.secret-key}，默认绑定
 * {@code FAQ_APP_SECRET_KEY}），AES-256-GCM 加密入库；主密钥轮换期可再配
 * {@code faq.openapi.secret-key-previous} 做灰度解密。GET 只回掩码，明文只在创建/轮换时
 * 由调用方自己持有。主密钥未配置时退化为明文存储并告警，保证本地开发不必先配密钥也能用。</p>
 *
 * <p>失败记录除自动退避外，还可由 {@link #retry} 手工重置为 PENDING 立即重排——它只改记录状态，
 * 不在这里发 HTTP，避免把管理端请求线程绑在下游超时上。</p>
 */
public class WebhookService {

    private static final Logger log = LoggerFactory.getLogger(WebhookService.class);

    /** 回调地址长度上限，与表结构一致。 */
    public static final int MAX_URL_LENGTH = 500;
    /** 密钥长度区间：短于 16 位做 HMAC 没有意义。 */
    public static final int MIN_SECRET_LENGTH = 16;

    public static final int MAX_SECRET_LENGTH = 128;
    /** 备注上限。 */
    public static final int MAX_REMARK_LENGTH = 200;
    /** 一次调度最多处理的条数，避免长时间占用调度线程。 */
    public static final int BATCH_SIZE = 20;

    /** 支持订阅的事件；faq.* / feedback.* 前缀也在匹配规则里。 */
    public static final Set<String> KNOWN_EVENTS = Set.of(
            "faq.created",
            "faq.updated",
            "faq.published",
            "faq.offline",
            "faq.deleted",
            "feedback",
            "feedback.negative",
            "feedback.positive");

    /** 退避秒数：30s / 2m / 10m / 1h / 6h。 */
    private static final long[] BACKOFF_SECONDS = {30, 120, 600, 3600, 21600};

    private static final String SQL_INSERT_HOOK = "INSERT INTO tenant_webhook "
            + "(tenant_id, url, secret, events, enabled, remark) VALUES (?, ?, ?, ?, ?, ?)";
    private static final String SQL_SELECT_HOOKS = "SELECT id, tenant_id, url, secret, events, enabled, remark, "
            + "created_at, updated_at FROM tenant_webhook WHERE tenant_id = ? AND deleted = 0 ORDER BY id";
    private static final String SQL_SELECT_HOOK = "SELECT id, tenant_id, url, secret, events, enabled, remark, "
            + "created_at, updated_at FROM tenant_webhook WHERE tenant_id = ? AND id = ? AND deleted = 0";
    private static final String SQL_INSERT_DELIVERY = "INSERT INTO webhook_delivery "
            + "(tenant_id, webhook_id, event_type, payload, status, attempts, next_retry_at) "
            + "VALUES (?, ?, ?, ?, 'PENDING', 0, ?)";
    private static final String SQL_DUE_DELIVERIES = "SELECT d.id, d.tenant_id, d.webhook_id, d.event_type, "
            + "d.payload, d.attempts, h.url, h.secret FROM webhook_delivery d "
            + "JOIN tenant_webhook h ON h.id = d.webhook_id AND h.deleted = 0 AND h.enabled = 1 "
            + "WHERE d.status = 'PENDING' AND d.next_retry_at <= ? ORDER BY d.id LIMIT " + BATCH_SIZE;
    /**
     * 原子占用：只有把 PENDING 改成 SENDING 的那个实例（受影响行数 1）才发 HTTP。
     * 多副本同时扫到同一条时，后者拿到 0 行，直接跳过，不会再发一次。
     */
    private static final String SQL_CLAIM = "UPDATE webhook_delivery SET status = 'SENDING', "
            + "locked_at = CURRENT_TIMESTAMP, attempts = attempts + 1 WHERE id = ? AND status = 'PENDING'";
    /** 回收僵尸占用：持有者崩溃会留下永远 SENDING 的记录，超过租约就还给调度队列。 */
    private static final String SQL_RELEASE_STALE = "UPDATE webhook_delivery SET status = 'PENDING', "
            + "locked_at = NULL WHERE status = 'SENDING' AND (locked_at IS NULL OR locked_at < ?)";

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;
    private final ApplicationEventPublisher eventPublisher;
    private final HttpClient httpClient;
    private final int maxAttempts;
    private final Duration timeout;
    /** 占用租约：SENDING 超过这个时长视为持有者已崩溃，可被其他实例回收。 */
    private final Duration claimLease;
    /** 可为 null：主密钥没配时密钥只能明文存，仅适合本地开发。 */
    private final SecretCipher cipher;

    public WebhookService(
            JdbcTemplate jdbcTemplate,
            ObjectMapper objectMapper,
            ApplicationEventPublisher eventPublisher,
            int maxAttempts,
            int timeoutSeconds,
            SecretCipher cipher) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
        this.eventPublisher = eventPublisher;
        this.maxAttempts = Math.max(1, maxAttempts);
        this.timeout = Duration.ofSeconds(Math.max(1, timeoutSeconds));
        // 租约比单次 HTTP 超时长一截：正常情况下发送一定先于租约到期，不会误回收正在投递的记录
        this.claimLease = Duration.ofSeconds(Math.max(60L, this.timeout.toSeconds() * 3));
        this.cipher = cipher;
        this.httpClient = HttpClient.newBuilder().connectTimeout(this.timeout).build();
        if (cipher == null) {
            log.warn("未配置 faq.openapi.secret-key（FAQ_APP_SECRET_KEY），WebHook 签名密钥将以明文入库；生产环境必须配置");
        }
    }

    // ---------------- 订阅 CRUD ----------------

    public List<WebhookView> list(Long tenantId) {
        return jdbcTemplate.query(SQL_SELECT_HOOKS, hookMapper(), tenantId);
    }

    public Long create(
            Long tenantId, String url, String secret, String events, Boolean enabled, String remark, String operator) {
        String cleanUrl = requireUrl(url);
        String cleanSecret = requireSecret(secret);
        String cleanEvents = normalizeEvents(events);
        String cleanRemark = trimTo(remark, MAX_REMARK_LENGTH);
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update(
                connection -> {
                    PreparedStatement ps =
                            connection.prepareStatement(SQL_INSERT_HOOK, Statement.RETURN_GENERATED_KEYS);
                    ps.setLong(1, tenantId);
                    ps.setString(2, cleanUrl);
                    ps.setString(3, storeSecret(cleanSecret));
                    ps.setString(4, cleanEvents);
                    ps.setInt(5, enabled == null || enabled ? 1 : 0);
                    ps.setString(6, cleanRemark);
                    return ps;
                },
                keyHolder);
        Map<String, Object> keys = keyHolder.getKeys();
        Object raw = keys == null
                ? null
                : (keys.size() == 1 ? keys.values().iterator().next() : keys.get("ID"));
        Number key = raw instanceof Number number ? number : null;
        if (key == null) {
            throw new BizException(ErrorCode.SYSTEM_ERROR, "WebHook 创建失败：未拿到主键");
        }
        Long id = key.longValue();
        audit(tenantId, "WEBHOOK_CREATE", id, "url=" + cleanUrl + ", events=" + cleanEvents, operator);
        return id;
    }

    public void update(
            Long tenantId,
            Long id,
            String url,
            String secret,
            String events,
            Boolean enabled,
            String remark,
            String operator) {
        WebhookView current = require(tenantId, id);
        String cleanUrl = url == null ? current.url() : requireUrl(url);
        String plainSecret = secret == null || secret.isBlank() ? null : requireSecret(secret);
        String storedSecret = plainSecret == null ? null : storeSecret(plainSecret);
        String cleanEvents = events == null ? current.events() : normalizeEvents(events);
        String cleanRemark = remark == null ? current.remark() : trimTo(remark, MAX_REMARK_LENGTH);
        if (storedSecret == null) {
            jdbcTemplate.update(
                    "UPDATE tenant_webhook SET url = ?, events = ?, enabled = ?, remark = ?, "
                            + "updated_at = CURRENT_TIMESTAMP WHERE tenant_id = ? AND id = ?",
                    cleanUrl,
                    cleanEvents,
                    enabled == null ? current.enabled() : enabled,
                    cleanRemark,
                    tenantId,
                    id);
        } else {
            jdbcTemplate.update(
                    "UPDATE tenant_webhook SET url = ?, secret = ?, events = ?, enabled = ?, "
                            + "remark = ?, updated_at = CURRENT_TIMESTAMP WHERE tenant_id = ? AND id = ?",
                    cleanUrl,
                    storedSecret,
                    cleanEvents,
                    enabled == null ? current.enabled() : enabled,
                    cleanRemark,
                    tenantId,
                    id);
        }
        audit(
                tenantId,
                "WEBHOOK_UPDATE",
                id,
                "url=" + cleanUrl + ", enabled=" + (enabled == null ? current.enabled() : enabled)
                        + (plainSecret == null ? "" : ", secret=rotated"),
                operator);
    }

    public void delete(Long tenantId, Long id, String operator) {
        WebhookView current = require(tenantId, id);
        jdbcTemplate.update(
                "UPDATE tenant_webhook SET deleted = 1, updated_at = CURRENT_TIMESTAMP "
                        + "WHERE tenant_id = ? AND id = ?",
                tenantId,
                id);
        audit(tenantId, "WEBHOOK_DELETE", id, "url=" + current.url(), operator);
    }

    private WebhookView require(Long tenantId, Long id) {
        List<WebhookView> list = jdbcTemplate.query(SQL_SELECT_HOOK, hookMapper(), tenantId, id);
        if (list.isEmpty()) {
            throw new BizException(ErrorCode.NOT_FOUND, "WebHook 不存在或已删除");
        }
        return list.get(0);
    }

    // ---------------- 投递记录 ----------------

    public PageResult<DeliveryView> deliveries(Long tenantId, Long webhookId, String status, int page, int size) {
        require(tenantId, webhookId);
        int safePage = Limits.page(page);
        int safeSize = Limits.size(size);
        StringBuilder where = new StringBuilder(" WHERE tenant_id = ? AND webhook_id = ?");
        List<Object> args = new ArrayList<>(List.of(tenantId, webhookId));
        if (status != null && !status.isBlank()) {
            String clean = status.trim().toUpperCase(Locale.ROOT);
            if (!Set.of("PENDING", "SUCCESS", "FAILED").contains(clean)) {
                throw new BizException(ErrorCode.PARAM_INVALID, "status 仅支持 PENDING/SUCCESS/FAILED");
            }
            where.append(" AND status = ?");
            args.add(clean);
        }
        Long total = jdbcTemplate.queryForObject(
                "SELECT COUNT(1) FROM webhook_delivery" + where, Long.class, args.toArray());
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(safeSize);
        pageArgs.add((safePage - 1) * safeSize);
        List<DeliveryView> rows = jdbcTemplate.query(
                "SELECT id, event_type, status, attempts, response_code, "
                        + "last_error, created_at, delivered_at FROM webhook_delivery" + where
                        + " ORDER BY id DESC LIMIT ? OFFSET ?",
                DELIVERY_MAPPER,
                pageArgs.toArray());
        return PageResult.of(total == null ? 0 : total, safePage, safeSize, rows);
    }

    /**
     * 手工重投一条未成功的投递记录：重置为 PENDING、清空尝试次数与退避时间，下一轮扫描就发出。
     *
     * <p>不在这里直接发 HTTP：重投是运维动作，不该让管理端请求线程卡在下游超时上；
     * 记录 ID 与 {@code X-FAQ-Delivery} 保持不变，对方仍可按它做幂等。</p>
     */
    public DeliveryView retry(Long tenantId, Long webhookId, Long deliveryId, String operator) {
        require(tenantId, webhookId);
        List<DeliveryView> rows = jdbcTemplate.query(
                "SELECT id, event_type, status, attempts, response_code, "
                        + "last_error, created_at, delivered_at FROM webhook_delivery "
                        + "WHERE tenant_id = ? AND webhook_id = ? AND id = ?",
                DELIVERY_MAPPER,
                tenantId,
                webhookId,
                deliveryId);
        if (rows.isEmpty()) {
            throw new BizException(ErrorCode.NOT_FOUND, "投递记录不存在");
        }
        DeliveryView current = rows.get(0);
        if ("SUCCESS".equals(current.status())) {
            throw new BizException(ErrorCode.FAQ_STATUS_INVALID, "该记录已投递成功，无需重投");
        }
        if ("SENDING".equals(current.status())) {
            // 别的实例正在投递，这里改状态会和它的回写打架；等租约回收后再重投
            throw new BizException(ErrorCode.FAQ_STATUS_INVALID, "该记录正在投递中，请稍后再试");
        }
        // 与入队同样的「提前 1 秒」处理：MySQL TIMESTAMP 秒级精度会四舍五入，写当前时刻可能被舍到下一秒
        jdbcTemplate.update(
                "UPDATE webhook_delivery SET status = 'PENDING', attempts = 0, "
                        + "response_code = NULL, last_error = NULL, next_retry_at = ?, locked_at = NULL "
                        + "WHERE tenant_id = ? AND webhook_id = ? AND id = ?",
                Timestamp.from(Instant.now().minusSeconds(1)),
                tenantId,
                webhookId,
                deliveryId);
        audit(tenantId, "WEBHOOK_RETRY", webhookId, "delivery=" + deliveryId, operator);
        log.info("[tenant={}] 手工重投 WebHook delivery={}（原状态 {}）", tenantId, deliveryId, current.status());
        return new DeliveryView(deliveryId, current.eventType(), "PENDING", 0, null, null, current.createdAt(), null);
    }

    /**
     * 立即投递一条测试事件，不入库（不占重试配额），返回对方响应码与耗时。
     */
    public TestResult test(Long tenantId, Long webhookId) {
        WebhookView hook = require(tenantId, webhookId);
        String secret = plainSecret(jdbcTemplate.queryForObject(
                "SELECT secret FROM tenant_webhook " + "WHERE tenant_id = ? AND id = ? AND deleted = 0",
                String.class,
                tenantId,
                webhookId));
        if (secret == null) {
            return new TestResult(false, 0, 0, "订阅密钥不可用（主密钥未配置或密文损坏），无法签名");
        }
        Map<String, Object> payload =
                envelope("webhook.test", tenantId, Map.of("webhookId", hook.id(), "message", "这是一条测试投递"));
        long start = System.currentTimeMillis();
        Attempt attempt = send(hook.url(), secret, payload, "webhook.test", null);
        long cost = System.currentTimeMillis() - start;
        return new TestResult(attempt.ok(), attempt.code(), cost, attempt.error());
    }

    // ---------------- 事件入队 ----------------

    /**
     * 业务事件入队：按租户的启用订阅逐个落 delivery，匹配不到订阅就什么也不做。
     * 任何异常只告警——WebHook 是旁路，不能影响主流程。
     */
    public void publish(Long tenantId, String eventType, Map<String, Object> data) {
        if (tenantId == null || eventType == null) {
            return;
        }
        try {
            List<WebhookView> hooks = jdbcTemplate.query(SQL_SELECT_HOOKS, hookMapper(), tenantId);
            if (hooks.isEmpty()) {
                return;
            }
            Map<String, Object> payload = envelope(eventType, tenantId, data);
            String body = objectMapper.writeValueAsString(payload);
            // 提前 1 秒到期：MySQL TIMESTAMP 是秒级精度且超精度会四舍五入，写"当前时刻"有概率被舍到下一秒，
            // 让本轮扫描错过、白等一个周期。入队即应尽快投递，这里直接写过去时间。
            Timestamp due = Timestamp.from(Instant.now().minusSeconds(1));
            for (WebhookView hook : hooks) {
                if (!hook.enabled() || !matches(hook.events(), eventType)) {
                    continue;
                }
                jdbcTemplate.update(SQL_INSERT_DELIVERY, tenantId, hook.id(), eventType, body, due);
            }
        } catch (RuntimeException | com.fasterxml.jackson.core.JsonProcessingException ex) {
            log.warn("[tenant={}] WebHook 事件入队失败 event={}：{}", tenantId, eventType, ex.getMessage());
        }
    }

    /** 事件匹配：`*` 全匹配，`faq.*` 前缀匹配，其余精确匹配；多个用逗号分隔。 */
    static boolean matches(String events, String eventType) {
        if (events == null || events.isBlank() || "*".equals(events.trim())) {
            return true;
        }
        for (String token : events.split(",")) {
            String t = token.trim().toLowerCase(Locale.ROOT);
            if (t.isEmpty()) {
                continue;
            }
            if ("*".equals(t) || t.equals(eventType)) {
                return true;
            }
            // 父级订阅：feedback 同时匹配 feedback.negative / feedback.positive
            if (eventType.startsWith(t + ".")) {
                return true;
            }
            if (t.endsWith(".*") && eventType.startsWith(t.substring(0, t.length() - 1))) {
                return true;
            }
        }
        return false;
    }

    // ---------------- 调度投递 ----------------

    /**
     * 投递到期的 PENDING 记录。
     * <p>先按租约回收崩溃实例留下的 SENDING，再逐条抢占——只有把状态从 PENDING 改成 SENDING
     * 的那个实例才发 HTTP。抢占失败说明另一个实例正在处理或已处理完，直接跳过。</p>
     *
     * @return 本轮实际投递条数（不是扫到的条数）
     */
    public int deliverDue() {
        int reclaimed = jdbcTemplate.update(
                SQL_RELEASE_STALE, Timestamp.from(Instant.now().minus(claimLease)));
        if (reclaimed > 0) {
            log.warn("WebHook 回收僵尸占用 {} 条（SENDING 超过 {}s）", reclaimed, claimLease.toSeconds());
        }
        List<DueDelivery> due = jdbcTemplate.query(SQL_DUE_DELIVERIES, DUE_MAPPER, Timestamp.from(Instant.now()));
        int handled = 0;
        for (DueDelivery d : due) {
            if (!claim(d.id())) {
                continue;
            }
            handled++;
            int attempts = d.attempts() + 1;
            Attempt attempt = sendRaw(d.url(), plainSecret(d.secret()), d.payload(), d.eventType(), d.id());
            if (attempt.ok()) {
                jdbcTemplate.update(
                        "UPDATE webhook_delivery SET status = 'SUCCESS', attempts = ?, "
                                + "response_code = ?, last_error = NULL, delivered_at = CURRENT_TIMESTAMP, "
                                + "locked_at = NULL WHERE id = ?",
                        attempts,
                        attempt.code(),
                        d.id());
            } else if (attempts >= maxAttempts) {
                jdbcTemplate.update(
                        "UPDATE webhook_delivery SET status = 'FAILED', attempts = ?, "
                                + "response_code = ?, last_error = ?, locked_at = NULL WHERE id = ?",
                        attempts,
                        attempt.code(),
                        trimTo(attempt.error(), 480),
                        d.id());
                log.warn(
                        "[tenant={}] WebHook 投递最终失败 delivery={} attempts={}：{}",
                        d.tenantId(),
                        d.id(),
                        attempts,
                        attempt.error());
            } else {
                long delay = BACKOFF_SECONDS[Math.min(attempts - 1, BACKOFF_SECONDS.length - 1)];
                jdbcTemplate.update(
                        "UPDATE webhook_delivery SET status = 'PENDING', attempts = ?, "
                                + "response_code = ?, last_error = ?, next_retry_at = ?, locked_at = NULL "
                                + "WHERE id = ?",
                        attempts,
                        attempt.code(),
                        trimTo(attempt.error(), 480),
                        Timestamp.from(Instant.now().plusSeconds(delay)),
                        d.id());
            }
        }
        return handled;
    }

    /** 抢占一条投递：返回 true 表示本次由我发送。 */
    private boolean claim(Long deliveryId) {
        return jdbcTemplate.update(SQL_CLAIM, deliveryId) == 1;
    }

    private Attempt send(String url, String secret, Map<String, Object> payload, String eventType, Long deliveryId) {
        String body;
        try {
            body = objectMapper.writeValueAsString(payload);
        } catch (com.fasterxml.jackson.core.JsonProcessingException ex) {
            return new Attempt(false, 0, "序列化失败：" + ex.getMessage());
        }
        return sendRaw(url, secret, body, eventType, deliveryId);
    }

    private Attempt sendRaw(String url, String secret, String body, String eventType, Long deliveryId) {
        if (secret == null) {
            return new Attempt(false, 0, "订阅密钥不可用（主密钥未配置或密文损坏），无法签名");
        }
        long timestamp = Instant.now().getEpochSecond();
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(url))
                .timeout(timeout)
                .header("Content-Type", "application/json; charset=utf-8")
                .header("User-Agent", "faq-platform-webhook/1.0")
                .header("X-FAQ-Event", eventType)
                .header("X-FAQ-Timestamp", String.valueOf(timestamp))
                .header("X-FAQ-Signature", "sha256=" + sign(secret, body, timestamp))
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
        if (deliveryId != null) {
            builder.header("X-FAQ-Delivery", String.valueOf(deliveryId));
        }
        try {
            HttpResponse<String> response =
                    httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            int code = response.statusCode();
            boolean ok = code >= 200 && code < 300;
            return new Attempt(ok, code, ok ? null : "HTTP " + code);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return new Attempt(false, 0, "投递被中断");
        } catch (Exception ex) {
            return new Attempt(false, 0, describe(ex));
        }
    }

    /**
     * JDK HttpClient 连接失败的异常常常 message 为 null，真正原因在 cause 里（如 Connection refused），
     * 这里向下找一层有消息的 cause，避免落库成 "ConnectException: null" 这种没法看的信息。
     */
    private static String describe(Throwable ex) {
        String message = ex.getMessage();
        Throwable root = ex;
        while ((message == null || message.isBlank()) && root.getCause() != null && root.getCause() != root) {
            root = root.getCause();
            message = root.getMessage();
        }
        if (message == null || message.isBlank()) {
            message = root.getClass().getSimpleName();
        }
        return (root == ex
                        ? ex.getClass().getSimpleName()
                        : ex.getClass().getSimpleName() + " <- "
                                + root.getClass().getSimpleName())
                + ": " + message;
    }

    /**
     * 签名串为 `timestamp + "." + body`，对方用同一密钥重算即可；时间戳参与签名是为了能判重放。
     */
    static String sign(String secret, String body, long timestamp) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            byte[] raw = mac.doFinal((timestamp + "." + body).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(raw);
        } catch (Exception ex) {
            throw new IllegalStateException("HMAC 初始化失败", ex);
        }
    }

    private Map<String, Object> envelope(String eventType, Long tenantId, Map<String, Object> data) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("event", eventType);
        payload.put("tenantId", tenantId);
        payload.put("occurredAt", Instant.now().toString());
        payload.put("data", data == null ? Map.of() : data);
        return payload;
    }

    // ---------------- 校验 ----------------

    static String requireUrl(String url) {
        String raw = url == null ? "" : url.trim();
        if (raw.isEmpty()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "url 不能为空");
        }
        if (raw.length() > MAX_URL_LENGTH) {
            throw new BizException(ErrorCode.PARAM_INVALID, "url 长度不能超过 " + MAX_URL_LENGTH);
        }
        URI uri;
        try {
            uri = URI.create(raw);
        } catch (IllegalArgumentException ex) {
            throw new BizException(ErrorCode.PARAM_INVALID, "url 不是合法的地址");
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if (!scheme.equals("http") && !scheme.equals("https")) {
            throw new BizException(ErrorCode.PARAM_INVALID, "url 仅支持 http / https");
        }
        if (uri.getHost() == null) {
            throw new BizException(ErrorCode.PARAM_INVALID, "url 缺少主机名");
        }
        return raw;
    }

    static String requireSecret(String secret) {
        String raw = secret == null ? "" : secret.trim();
        if (raw.length() < MIN_SECRET_LENGTH || raw.length() > MAX_SECRET_LENGTH) {
            throw new BizException(
                    ErrorCode.PARAM_INVALID, "secret 长度需在 " + MIN_SECRET_LENGTH + "-" + MAX_SECRET_LENGTH + " 之间");
        }
        return raw;
    }

    /** 事件列表规范化：小写、去空、去重保序；未知事件名 400，避免订阅了永远不触发的事件。 */
    static String normalizeEvents(String events) {
        if (events == null || events.isBlank()) {
            return "*";
        }
        Set<String> out = new LinkedHashSet<>();
        for (String token : events.split(",")) {
            String t = token.trim().toLowerCase(Locale.ROOT);
            if (t.isEmpty()) {
                continue;
            }
            boolean known = "*".equals(t)
                    || KNOWN_EVENTS.contains(t)
                    || (t.endsWith(".*")
                            && KNOWN_EVENTS.stream().anyMatch(e -> e.startsWith(t.substring(0, t.length() - 1))));
            if (!known) {
                throw new BizException(ErrorCode.PARAM_INVALID, "未知事件：" + t + "，可选 " + KNOWN_EVENTS);
            }
            out.add(t);
        }
        return out.isEmpty() ? "*" : String.join(",", out);
    }

    private static String trimTo(String value, int max) {
        if (value == null) {
            return null;
        }
        String v = value.trim();
        return v.length() <= max ? v : v.substring(0, max);
    }

    private void audit(Long tenantId, String action, Long webhookId, String detail, String operator) {
        eventPublisher.publishEvent(new FaqAuditEvent(tenantId, action, "webhook:" + webhookId, detail, operator));
    }

    // ---------------- record ----------------

    public record WebhookView(
            Long id,
            String url,
            String secretMasked,
            String events,
            boolean enabled,
            String remark,
            Instant createdAt,
            Instant updatedAt) {}

    public record DeliveryView(
            Long id,
            String eventType,
            String status,
            int attempts,
            Integer responseCode,
            String lastError,
            Instant createdAt,
            Instant deliveredAt) {}

    public record TestResult(boolean ok, int responseCode, long costMs, String error) {}

    record Attempt(boolean ok, int code, String error) {}

    record DueDelivery(
            Long id,
            Long tenantId,
            Long webhookId,
            String eventType,
            String payload,
            int attempts,
            String url,
            String secret) {}

    private static String mask(String secret) {
        if (secret == null || secret.length() < 8) {
            return "****";
        }
        return secret.substring(0, 4) + "****" + secret.substring(secret.length() - 4);
    }

    private RowMapper<WebhookView> hookMapper() {
        return (rs, rowNum) -> new WebhookView(
                rs.getLong("id"),
                rs.getString("url"),
                mask(plainSecret(rs.getString("secret"))),
                rs.getString("events"),
                rs.getInt("enabled") == 1,
                rs.getString("remark"),
                toInstant(rs.getTimestamp("created_at")),
                toInstant(rs.getTimestamp("updated_at")));
    }

    /** 入库前加密；主密钥未配置时原样存明文（构造时已告警，只适合本地开发）。 */
    private String storeSecret(String plain) {
        return cipher == null ? plain : cipher.encrypt(plain);
    }

    /** 读取密钥：历史明文原样返回，密文尝试解密；解不开返回 null，由调用方按不可用处理。 */
    private String plainSecret(String stored) {
        if (stored == null || !SecretCipher.isCipher(stored)) {
            return stored;
        }
        if (cipher == null) {
            log.warn("WebHook 密钥是密文，但主密钥未配置，无法解密");
            return null;
        }
        try {
            return cipher.decrypt(stored);
        } catch (IllegalArgumentException ex) {
            log.warn("WebHook 密钥解密失败：{}", ex.getMessage());
            return null;
        }
    }

    private static final RowMapper<DeliveryView> DELIVERY_MAPPER = (rs, rowNum) -> new DeliveryView(
            rs.getLong("id"),
            rs.getString("event_type"),
            rs.getString("status"),
            rs.getInt("attempts"),
            (Integer) rs.getObject("response_code"),
            rs.getString("last_error"),
            toInstant(rs.getTimestamp("created_at")),
            toInstant(rs.getTimestamp("delivered_at")));

    private static final RowMapper<DueDelivery> DUE_MAPPER = (rs, rowNum) -> new DueDelivery(
            rs.getLong("id"),
            rs.getLong("tenant_id"),
            rs.getLong("webhook_id"),
            rs.getString("event_type"),
            rs.getString("payload"),
            rs.getInt("attempts"),
            rs.getString("url"),
            rs.getString("secret"));

    /** MySQL 驱动可能把 TIMESTAMP 读成 LocalDateTime，统一转 Instant。 */
    private static Instant toInstant(Timestamp ts) {
        return ts == null ? null : ts.toInstant();
    }
}
