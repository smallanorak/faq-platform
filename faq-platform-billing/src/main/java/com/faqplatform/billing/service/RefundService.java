package com.faqplatform.billing.service;

import com.faqplatform.billing.service.RefundTxService.RefundRecord;
import com.faqplatform.core.audit.AuditAction;
import com.faqplatform.core.event.FaqAuditEvent;
import com.faqplatform.core.exception.BizException;
import com.faqplatform.core.exception.ErrorCode;
import com.faqplatform.core.spi.PaymentGateway;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;

/**
 * 平台退款编排：预约（事务）→ 渠道（事务外）→ 渠道结果（事务）→ 本地回退（事务）。
 *
 * <p>渠道调用一律使用退款单号作为幂等键。渠道超时或返回未知时只落 UNKNOWN，
 * 后续由 {@link com.faqplatform.billing.schedule.RefundRetryJob} 查询，不盲目重试。</p>
 */
public class RefundService {

    private static final Logger log = LoggerFactory.getLogger(RefundService.class);

    private static final int MAX_ATTEMPTS = 10;
    private static final int PENDING_TIMEOUT_MINUTES = 2;
    private static final List<String> OPEN_STATUSES =
            List.of("PENDING", "CHANNEL_PROCESSING", "CHANNEL_SUCCESS", "UNKNOWN");

    private final RefundTxService tx;
    private final org.springframework.jdbc.core.JdbcTemplate jdbc;
    private final MeterRegistry meterRegistry;
    private final ApplicationEventPublisher events;
    private final Map<String, PaymentGateway> gateways = new LinkedHashMap<>();

    public RefundService(
            RefundTxService tx, List<PaymentGateway> gateways, org.springframework.jdbc.core.JdbcTemplate jdbc) {
        this(tx, gateways, jdbc, null, null);
    }

    public RefundService(
            RefundTxService tx,
            List<PaymentGateway> gateways,
            org.springframework.jdbc.core.JdbcTemplate jdbc,
            MeterRegistry meterRegistry,
            ApplicationEventPublisher events) {
        this.tx = tx;
        this.jdbc = jdbc;
        this.meterRegistry = meterRegistry;
        this.events = events;
        gateways.forEach(g -> this.gateways.put(g.channel(), g));
        registerGauges();
    }

    public PaymentService.RefundView refund(
            long tenantId, String outTradeNo, long amountCent, String reason, String operator, String idempotencyKey) {
        String key = normalizeIdempotencyKey(tenantId, outTradeNo, amountCent, operator, idempotencyKey);
        if (key != null) {
            var existing = tx.findByIdempotencyKey(tenantId, key);
            if (existing.isPresent()) {
                RefundRecord refund = existing.get();
                if (!refund.outTradeNo().equals(outTradeNo) || refund.amountCent() != amountCent) {
                    throw new BizException(ErrorCode.BIL_REFUND_IDEMPOTENCY_CONFLICT);
                }
                return resume(refund);
            }
        }
        RefundRecord reservation = tx.reserve(tenantId, outTradeNo, amountCent, reason, operator, key);
        if (!reservation.outTradeNo().equals(outTradeNo) || reservation.amountCent() != amountCent) {
            throw new BizException(ErrorCode.BIL_REFUND_IDEMPOTENCY_CONFLICT);
        }
        if (!"PENDING".equals(reservation.status())) {
            return resume(reservation);
        }

        if (!tx.markChannelProcessing(reservation.id())) {
            RefundRecord current =
                    tx.findById(reservation.id()).orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "退款单不存在"));
            return resume(current);
        }
        PaymentGateway gateway = gateways.get(reservation.channel());
        if (gateway == null) {
            tx.markFailedAndRelease(reservation.id(), "支付通道不存在");
            throw new BizException(ErrorCode.PARAM_INVALID, "支付通道不存在，不能退款");
        }
        PaymentGateway.RefundResult result;
        try {
            result = gateway.refund(new PaymentGateway.RefundRequest(
                    reservation.outTradeNo(),
                    reservation.outRefundNo(),
                    reservation.amountCent(),
                    reservation.totalCent(),
                    reason));
        } catch (RuntimeException ex) {
            log.warn("退款 {} 渠道调用异常，状态置 UNKNOWN 等待查询：{}", reservation.outRefundNo(), ex.getMessage());
            channelError(reservation.channel());
            tx.markUnknown(reservation.id(), ex.getMessage(), retryMinutes(1));
            return view(reservation.id());
        }
        if (!result.success()) {
            channelError(reservation.channel());
            tx.markFailedAndRelease(reservation.id(), result.message());
            throw new BizException(ErrorCode.BIL_REFUND_CHANNEL_FAILED, "渠道退款失败：" + result.message());
        }
        tx.markChannelSuccess(reservation.id(), result.channelRefundNo());
        audit(AuditAction.REFUND_CHANNEL_SUCCESS, reservation, "channelRefundNo=" + result.channelRefundNo(), operator);
        applyLocalQuietly(reservation.id());
        log.info("订单 {} 退款 {} 分已受理，退款单 {}", outTradeNo, amountCent, reservation.outRefundNo());
        return view(reservation.id());
    }

    public PaymentService.RefundView refundByPlatform(
            String outTradeNo, long amountCent, String reason, String operator, String idempotencyKey) {
        Long tenantId = jdbc
                .queryForList("SELECT tenant_id FROM payment_order WHERE out_trade_no = ?", Long.class, outTradeNo)
                .stream()
                .findFirst()
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "订单不存在"));
        return refund(tenantId, outTradeNo, amountCent, reason, operator, idempotencyKey);
    }

    public List<PaymentService.RefundView> refunds(long tenantId, String outTradeNo) {
        return tx.listByOrder(tenantId, outTradeNo).stream().map(this::toView).toList();
    }

    public List<PaymentService.RefundView> refundsByPlatform(String outTradeNo) {
        Long tenantId = jdbc
                .queryForList("SELECT tenant_id FROM payment_order WHERE out_trade_no = ?", Long.class, outTradeNo)
                .stream()
                .findFirst()
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "订单不存在"));
        return refunds(tenantId, outTradeNo);
    }

    public List<PaymentService.RefundView> refundsByStatus(String status, int limit) {
        return tx.listByStatus(status, limit).stream().map(this::toView).toList();
    }

    public PaymentService.RefundView find(String outRefundNo) {
        return toView(
                tx.findById(findId(outRefundNo)).orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "退款单不存在")));
    }

    /**
     * 补偿重试：已到 CHANNEL_SUCCESS 只补本地；其余状态先查渠道，再决定成功/失败/继续等待。
     */
    public PaymentService.RefundView retry(String outRefundNo, String operator) {
        RefundRecord refund =
                tx.findById(findId(outRefundNo)).orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "退款单不存在"));
        if ("SUCCESS".equals(refund.status())) {
            return toView(refund);
        }
        if ("MANUAL_REVIEW".equals(refund.status())) {
            throw new BizException(ErrorCode.PARAM_INVALID, "该退款单已转人工复核，不能自动重试");
        }
        if ("FAILED".equals(refund.status())) {
            throw new BizException(ErrorCode.PARAM_INVALID, "该退款单已失败，不能重试");
        }
        if ("CHANNEL_SUCCESS".equals(refund.status())) {
            applyLocalQuietly(refund.id());
            return view(refund.id());
        }
        if (refund.attempts() >= MAX_ATTEMPTS) {
            markManualReview(refund, "自动补偿超过 " + MAX_ATTEMPTS + " 次：" + refund.errorMsg());
            return view(refund.id());
        }
        PaymentGateway gateway = gateways.get(refund.channel());
        if (gateway == null) {
            markManualReview(refund, "支付通道不存在");
            return view(refund.id());
        }
        audit(AuditAction.REFUND_RETRY, refund, "status=" + refund.status(), operator);
        PaymentGateway.RefundQueryResult result;
        try {
            result = gateway.queryRefund(
                    new PaymentGateway.RefundQueryRequest(refund.outTradeNo(), refund.outRefundNo()));
        } catch (RuntimeException ex) {
            log.warn("退款 {} 补偿查询异常，继续等待：{}", outRefundNo, ex.getMessage());
            channelError(refund.channel());
            tx.markUnknown(refund.id(), "补偿查询异常：" + ex.getMessage(), retryMinutes(refund.attempts() + 1));
            return view(refund.id());
        }
        if (result.success()) {
            tx.markChannelSuccess(refund.id(), result.channelRefundNo());
            audit(AuditAction.REFUND_CHANNEL_SUCCESS, refund, "channelRefundNo=" + result.channelRefundNo(), operator);
            applyLocalQuietly(refund.id());
            return view(refund.id());
        }
        if (result.failed()) {
            tx.markFailedAndRelease(refund.id(), result.message());
            return view(refund.id());
        }
        int nextAttempts = refund.attempts() + 1;
        if (nextAttempts >= MAX_ATTEMPTS) {
            markManualReview(refund, "自动补偿超过 " + MAX_ATTEMPTS + " 次：" + result.message());
        } else {
            tx.markUnknown(refund.id(), result.message(), retryMinutes(nextAttempts));
        }
        log.info("退款 {} 补偿查询结果 {}，操作人 {}", outRefundNo, result.state(), operator);
        return view(refund.id());
    }

    /** 人工确认渠道未退款后释放预留，需平台双人复核后调用。 */
    public PaymentService.RefundView resolveManual(String outRefundNo, String operator, String note) {
        RefundRecord refund =
                tx.findById(findId(outRefundNo)).orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "退款单不存在"));
        tx.resolveManualAsFailed(refund.id(), operator, note);
        return view(refund.id());
    }

    /** 扫描到期的退款单，逐笔补偿；单笔异常不影响后续单子。 */
    public int retryDue(int limit) {
        tx.markStalePendingAsUnknown(PENDING_TIMEOUT_MINUTES);
        List<String> due = jdbc.query(
                "SELECT out_refund_no FROM payment_refund "
                        + "WHERE status IN ('PENDING','CHANNEL_PROCESSING','UNKNOWN','CHANNEL_SUCCESS') "
                        + "AND (next_retry_at IS NULL OR next_retry_at <= CURRENT_TIMESTAMP) "
                        + "ORDER BY id LIMIT ?",
                (rs, i) -> rs.getString("out_refund_no"),
                Math.min(Math.max(limit, 1), 200));
        int done = 0;
        for (String outRefundNo : due) {
            try {
                retry(outRefundNo, "scheduler");
                done++;
            } catch (RuntimeException ex) {
                log.warn("退款补偿 {} 失败：{}", outRefundNo, ex.getMessage());
            }
        }
        return done;
    }

    private void applyLocalQuietly(long refundId) {
        try {
            tx.applyLocal(refundId);
        } catch (RuntimeException ex) {
            localFailure();
            tx.findById(refundId)
                    .ifPresent(refund ->
                            audit(AuditAction.REFUND_LOCAL_FAIL, refund, "error=" + ex.getMessage(), "system"));
            log.error("退款 {} 渠道已成功但本地回退失败，保留 CHANNEL_SUCCESS 等待补偿：{}", refundId, ex.getMessage());
        }
    }

    private void markManualReview(RefundRecord refund, String message) {
        tx.markManualReview(refund.id(), message);
        manualReview();
        audit(AuditAction.REFUND_MANUAL_REVIEW, refund, "reason=" + message, "system");
    }

    private static int retryMinutes(int attempt) {
        return switch (Math.max(attempt, 1)) {
            case 1 -> 1;
            case 2 -> 5;
            case 3 -> 30;
            case 4 -> 120;
            default -> 360;
        };
    }

    private void registerGauges() {
        if (meterRegistry == null) {
            return;
        }
        OPEN_STATUSES.forEach(status -> Gauge.builder("faq_refund_pending_count", this, s -> s.countStatus(status))
                .tag("status", status)
                .register(meterRegistry));
        Gauge.builder("faq_refund_oldest_age_seconds", this, RefundService::oldestOpenAgeSeconds)
                .register(meterRegistry);
    }

    private long countStatus(String status) {
        Long count = jdbc.queryForObject("SELECT COUNT(1) FROM payment_refund WHERE status = ?", Long.class, status);
        return count == null ? 0 : count;
    }

    private double oldestOpenAgeSeconds() {
        try {
            Timestamp oldest = jdbc.queryForObject(
                    "SELECT MIN(created_at) FROM payment_refund "
                            + "WHERE status IN ('PENDING','CHANNEL_PROCESSING','CHANNEL_SUCCESS','UNKNOWN')",
                    Timestamp.class);
            if (oldest == null) {
                return 0;
            }
            return Math.max(
                    0, Duration.between(oldest.toInstant(), Instant.now()).getSeconds());
        } catch (RuntimeException ex) {
            return 0;
        }
    }

    private void channelError(String channel) {
        if (meterRegistry == null) {
            return;
        }
        Counter.builder("faq_refund_channel_errors_total")
                .tag("channel", channel == null ? "unknown" : channel)
                .register(meterRegistry)
                .increment();
    }

    private void localFailure() {
        if (meterRegistry != null) {
            Counter.builder("faq_refund_local_failures_total")
                    .register(meterRegistry)
                    .increment();
        }
    }

    private void manualReview() {
        if (meterRegistry != null) {
            Counter.builder("faq_refund_manual_review_total")
                    .register(meterRegistry)
                    .increment();
        }
    }

    private void audit(AuditAction action, RefundRecord refund, String detail, String operator) {
        if (events == null) {
            return;
        }
        events.publishEvent(new FaqAuditEvent(
                refund.tenantId(),
                action.name(),
                "refund:" + refund.outRefundNo(),
                "order=" + refund.outTradeNo() + ",amountCent=" + refund.amountCent() + ",channel=" + refund.channel()
                        + "," + detail,
                operator));
    }

    /** 幂等重放只恢复已有退款单：渠道已成功补本地，其余状态交给补偿任务，不重复调渠道。 */
    private PaymentService.RefundView resume(RefundRecord refund) {
        if ("CHANNEL_SUCCESS".equals(refund.status())) {
            applyLocalQuietly(refund.id());
        }
        return view(refund.id());
    }

    private PaymentService.RefundView view(long refundId) {
        return tx.findById(refundId)
                .map(this::toView)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "退款单不存在"));
    }

    private PaymentService.RefundView toView(RefundRecord refund) {
        return new PaymentService.RefundView(
                refund.outRefundNo(),
                refund.outTradeNo(),
                refund.channel(),
                refund.amountCent(),
                refund.totalCent(),
                refund.status(),
                refund.channelRefundNo(),
                refund.errorMsg(),
                refund.attempts(),
                refund.nextRetryAt(),
                refund.localDone());
    }

    private long findId(String outRefundNo) {
        return jdbc
                .queryForList("SELECT id FROM payment_refund WHERE out_refund_no = ?", Long.class, outRefundNo)
                .stream()
                .findFirst()
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "退款单不存在"));
    }

    private static String normalizeIdempotencyKey(
            long tenantId, String outTradeNo, long amountCent, String operator, String key) {
        if (key != null && !key.isBlank()) {
            String trimmed = key.trim();
            if (trimmed.length() > 128) {
                throw new BizException(ErrorCode.PARAM_INVALID, "Idempotency-Key 不能超过 128 个字符");
            }
            return trimmed;
        }
        // 未传幂等键时按「租户+订单+金额+操作人+5 分钟窗口」生成，避免重复点击在窗口内退多笔。
        long bucket = java.time.Instant.now().getEpochSecond() / 300;
        String source = tenantId + "|" + outTradeNo + "|" + amountCent + "|" + operator + "|" + bucket;
        try {
            byte[] digest = java.security.MessageDigest.getInstance("SHA-256")
                    .digest(source.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            return "auto:" + java.util.HexFormat.of().formatHex(digest);
        } catch (java.security.NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 不可用", ex);
        }
    }
}
