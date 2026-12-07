package com.faqplatform.billing.service;

import com.faqplatform.core.exception.BizException;
import com.faqplatform.core.exception.ErrorCode;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.transaction.annotation.Transactional;

/**
 * 退款事务边界：预约、渠道状态落库、本地回退与失败释放都在独立事务里完成。
 *
 * <p>所有方法只做数据库操作，不调用渠道；渠道调用由 {@link RefundService} 在事务外执行，
 * 避免长事务占住订单行，也避免渠道超时把本地事务拖死。</p>
 */
public class RefundTxService {

    private static final int ERROR_LEN = 250;

    private final JdbcTemplate jdbc;
    private final BillingService billing;

    public RefundTxService(JdbcTemplate jdbc, BillingService billing) {
        this.jdbc = jdbc;
        this.billing = billing;
    }

    /**
     * 预约退款：锁订单、占订单在途金额、写退款单，再占余额或账单资金。
     *
     * <p>同一幂等键直接返回已有退款单；同一订单的并发退款由订单行锁串行化。</p>
     */
    @Transactional
    public RefundRecord reserve(
            long tenantId, String outTradeNo, long amountCent, String reason, String operator, String idempotencyKey) {
        if (idempotencyKey != null && !idempotencyKey.isBlank()) {
            Optional<RefundRecord> existing = findByIdempotencyKey(tenantId, idempotencyKey);
            if (existing.isPresent()) {
                return existing.get();
            }
        }
        List<RefundOrderRow> rows = jdbc.query(
                "SELECT id, amount_cent, refund_cent, refunding_cent, status, scene, channel, bill_id "
                        + "FROM payment_order WHERE tenant_id = ? AND out_trade_no = ? FOR UPDATE",
                (rs, i) -> new RefundOrderRow(
                        rs.getLong("id"),
                        rs.getLong("amount_cent"),
                        rs.getLong("refund_cent"),
                        rs.getLong("refunding_cent"),
                        rs.getString("status"),
                        rs.getString("scene"),
                        rs.getString("channel"),
                        rs.getObject("bill_id", Long.class)),
                tenantId,
                outTradeNo);
        if (rows.isEmpty()) {
            throw new BizException(ErrorCode.NOT_FOUND, "订单不存在");
        }
        RefundOrderRow order = rows.get(0);
        if (!"PAID".equals(order.status()) && !"PARTIAL_REFUND".equals(order.status())) {
            throw new BizException(ErrorCode.PARAM_INVALID, "订单状态为 " + order.status() + "，不能退款");
        }
        if ("SUBSCRIBE".equals(order.scene())) {
            throw new BizException(ErrorCode.PARAM_INVALID, "订阅退款需运营线下处理");
        }
        long refundable = order.amountCent() - order.refundCent() - order.refundingCent();
        if (amountCent <= 0 || amountCent > refundable) {
            throw new BizException(ErrorCode.BIL_REFUND_CONFLICT, "退款金额需在 1 到 " + Math.max(refundable, 0) + " 分之间");
        }
        if ("BILL".equals(order.scene()) && order.billId() == null) {
            throw new BizException(ErrorCode.PARAM_INVALID, "账单订单缺少账单 ID，不能退款");
        }

        String outRefundNo = newOutRefundNo();
        KeyHolder keys = new GeneratedKeyHolder();
        try {
            jdbc.update(
                    connection -> {
                        PreparedStatement ps = connection.prepareStatement(
                                "INSERT INTO payment_refund (tenant_id, out_trade_no, out_refund_no, idempotency_key, "
                                        + "channel, amount_cent, total_cent, reason, status, operator, local_done) "
                                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, 'PENDING', ?, 0)",
                                Statement.RETURN_GENERATED_KEYS);
                        ps.setLong(1, tenantId);
                        ps.setString(2, outTradeNo);
                        ps.setString(3, outRefundNo);
                        ps.setString(4, idempotencyKey);
                        ps.setString(5, order.channel());
                        ps.setLong(6, amountCent);
                        ps.setLong(7, order.amountCent());
                        ps.setString(8, reason);
                        ps.setString(9, operator);
                        return ps;
                    },
                    keys);
        } catch (org.springframework.dao.DuplicateKeyException ex) {
            if (idempotencyKey != null) {
                Optional<RefundRecord> existing = findByIdempotencyKey(tenantId, idempotencyKey);
                if (existing.isPresent()) {
                    return existing.get();
                }
            }
            throw ex;
        }
        long refundId = generatedId(keys);

        int reserved = jdbc.update(
                "UPDATE payment_order SET refunding_cent = refunding_cent + ? "
                        + "WHERE id = ? AND amount_cent - refund_cent - refunding_cent >= ?",
                amountCent,
                order.id(),
                amountCent);
        if (reserved != 1) {
            throw new BizException(ErrorCode.BIL_REFUND_CONFLICT);
        }
        if ("BILL".equals(order.scene())) {
            billing.reserveBillRefund(tenantId, order.billId(), outRefundNo, amountCent);
        } else {
            billing.reserveRefundBalance(tenantId, amountCent, outRefundNo);
        }
        return findById(refundId).orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "退款单创建失败"));
    }

    @Transactional
    public boolean markChannelProcessing(long refundId) {
        return jdbc.update(
                        "UPDATE payment_refund SET status = 'CHANNEL_PROCESSING', last_attempt_at = CURRENT_TIMESTAMP "
                                + "WHERE id = ? AND status = 'PENDING'",
                        refundId)
                == 1;
    }

    @Transactional
    public void markChannelSuccess(long refundId, String channelRefundNo) {
        jdbc.update(
                "UPDATE payment_refund SET status = 'CHANNEL_SUCCESS', channel_refund_no = ?, error_msg = NULL, "
                        + "next_retry_at = NULL WHERE id = ? AND status IN ('PENDING','CHANNEL_PROCESSING','UNKNOWN')",
                channelRefundNo,
                refundId);
    }

    /**
     * 补偿扫描前把超时仍停在 PENDING 的单子置 UNKNOWN：进程在「预约成功、提交渠道前」崩溃时，
     * 订单和余额预留会一直占着，必须先交给查询/重试收敛。
     */
    @Transactional
    public int markStalePendingAsUnknown(int timeoutMinutes) {
        return jdbc.update(
                "UPDATE payment_refund SET status = 'UNKNOWN', attempts = attempts + 1, "
                        + "error_msg = '提交渠道超时，等待查询', last_attempt_at = CURRENT_TIMESTAMP, "
                        + "next_retry_at = CURRENT_TIMESTAMP "
                        + "WHERE status = 'PENDING' AND COALESCE(last_attempt_at, created_at) < ?",
                Timestamp.valueOf(LocalDateTime.now().minusMinutes(Math.max(timeoutMinutes, 1))));
    }

    @Transactional
    public void markUnknown(long refundId, String message, int retryMinutes) {
        jdbc.update(
                "UPDATE payment_refund SET status = 'UNKNOWN', attempts = attempts + 1, error_msg = ?, "
                        + "last_attempt_at = CURRENT_TIMESTAMP, next_retry_at = ? "
                        + "WHERE id = ? AND status IN ('PENDING','CHANNEL_PROCESSING','UNKNOWN')",
                truncate(message),
                Timestamp.valueOf(LocalDateTime.now().plusMinutes(Math.max(retryMinutes, 1))),
                refundId);
    }

    /** 渠道明确失败：释放订单、余额或账单预留，状态置 FAILED。 */
    @Transactional
    public void markFailedAndRelease(long refundId, String message) {
        Optional<RefundRecord> found = findById(refundId);
        if (found.isEmpty()) {
            return;
        }
        RefundRecord refund = found.get();
        if ("SUCCESS".equals(refund.status()) || "CHANNEL_SUCCESS".equals(refund.status())) {
            return;
        }
        int updated = jdbc.update(
                "UPDATE payment_refund SET status = 'FAILED', local_done = 0, error_msg = ?, "
                        + "next_retry_at = NULL WHERE id = ? "
                        + "AND status IN ('PENDING','CHANNEL_PROCESSING','UNKNOWN')",
                truncate(message),
                refundId);
        if (updated != 1) {
            return;
        }
        releaseOrderReservation(refund.tenantId(), refund.outTradeNo(), refund.amountCent());
        if ("BILL".equals(refund.scene())) {
            billing.releaseBillRefund(refund.tenantId(), refund.outRefundNo());
        } else {
            billing.releaseRefundReservation(refund.tenantId(), refund.outRefundNo());
        }
    }

    /** 本地回退：先回退余额/账单，再更新订单已退金额与退款单 SUCCESS。 */
    @Transactional
    public void applyLocal(long refundId) {
        Optional<RefundRecord> found = findById(refundId);
        if (found.isEmpty()) {
            throw new BizException(ErrorCode.NOT_FOUND, "退款单不存在");
        }
        RefundRecord refund = found.get();
        if (refund.localDone() || "SUCCESS".equals(refund.status())) {
            return;
        }
        if (!"CHANNEL_SUCCESS".equals(refund.status())) {
            throw new BizException(ErrorCode.PARAM_INVALID, "退款单状态为 " + refund.status() + "，不能回退本地");
        }
        List<RefundOrderRow> rows = jdbc.query(
                "SELECT id, amount_cent, refund_cent, refunding_cent, status, scene, channel, bill_id "
                        + "FROM payment_order WHERE tenant_id = ? AND out_trade_no = ? FOR UPDATE",
                (rs, i) -> new RefundOrderRow(
                        rs.getLong("id"),
                        rs.getLong("amount_cent"),
                        rs.getLong("refund_cent"),
                        rs.getLong("refunding_cent"),
                        rs.getString("status"),
                        rs.getString("scene"),
                        rs.getString("channel"),
                        rs.getObject("bill_id", Long.class)),
                refund.tenantId(),
                refund.outTradeNo());
        if (rows.isEmpty()) {
            throw new BizException(ErrorCode.NOT_FOUND, "退款订单不存在");
        }
        RefundOrderRow order = rows.get(0);
        if ("BILL".equals(refund.scene())) {
            billing.applyBillRefund(refund.tenantId(), order.billId(), refund.outRefundNo(), refund.amountCent());
        } else {
            billing.refundBalance(
                    refund.tenantId(),
                    refund.amountCent(),
                    "refund:" + refund.outRefundNo(),
                    refund.outTradeNo(),
                    refund.reason());
            billing.settleRefundReservation(refund.tenantId(), refund.outRefundNo());
        }
        long refunded = order.refundCent() + refund.amountCent();
        int rowsUpdated = jdbc.update(
                "UPDATE payment_order SET refund_cent = refund_cent + ?, "
                        + "refunding_cent = GREATEST(refunding_cent - ?, 0), status = ?, "
                        + "refunded_at = CURRENT_TIMESTAMP WHERE id = ? AND refunding_cent >= ?",
                refund.amountCent(),
                refund.amountCent(),
                refunded >= order.amountCent() ? "REFUNDED" : "PARTIAL_REFUND",
                order.id(),
                refund.amountCent());
        if (rowsUpdated != 1) {
            throw new BizException(ErrorCode.BIL_REFUND_CONFLICT, "订单退款预留已变化，不能完成回退");
        }
        jdbc.update(
                "UPDATE payment_refund SET status = 'SUCCESS', local_done = 1, error_msg = NULL, "
                        + "next_retry_at = NULL WHERE id = ? AND status = 'CHANNEL_SUCCESS'",
                refundId);
    }

    @Transactional
    public void markManualReview(long refundId, String message) {
        jdbc.update(
                "UPDATE payment_refund SET status = 'MANUAL_REVIEW', error_msg = ?, next_retry_at = NULL "
                        + "WHERE id = ? AND status IN ('PENDING','CHANNEL_PROCESSING','UNKNOWN')",
                truncate(message),
                refundId);
    }

    /** 人工确认渠道未退款后释放预留并把退款单置 FAILED。 */
    @Transactional
    public void resolveManualAsFailed(long refundId, String operator, String note) {
        Optional<RefundRecord> found = findById(refundId);
        if (found.isEmpty()) {
            throw new BizException(ErrorCode.NOT_FOUND, "退款单不存在");
        }
        RefundRecord refund = found.get();
        if (!"MANUAL_REVIEW".equals(refund.status())) {
            throw new BizException(ErrorCode.PARAM_INVALID, "只有 MANUAL_REVIEW 状态可以人工处理");
        }
        int updated = jdbc.update(
                "UPDATE payment_refund SET status = 'FAILED', local_done = 0, error_msg = ?, "
                        + "next_retry_at = NULL WHERE id = ? AND status = 'MANUAL_REVIEW'",
                truncate("人工确认渠道未退款：" + (note == null ? "" : note) + "；操作人 " + operator),
                refundId);
        if (updated != 1) {
            throw new BizException(ErrorCode.PARAM_INVALID, "退款单状态已变化，请刷新后重试");
        }
        releaseOrderReservation(refund.tenantId(), refund.outTradeNo(), refund.amountCent());
        if ("BILL".equals(refund.scene())) {
            billing.releaseBillRefund(refund.tenantId(), refund.outRefundNo());
        } else {
            billing.releaseRefundReservation(refund.tenantId(), refund.outRefundNo());
        }
    }

    public Optional<RefundRecord> findById(long refundId) {
        List<RefundRecord> rows = jdbc.query(
                "SELECT r.*, o.scene AS order_scene, o.bill_id AS order_bill_id "
                        + "FROM payment_refund r LEFT JOIN payment_order o ON o.out_trade_no = r.out_trade_no "
                        + "WHERE r.id = ?",
                REFUND_MAPPER,
                refundId);
        return rows.stream().findFirst();
    }

    public Optional<RefundRecord> findByIdempotencyKey(long tenantId, String idempotencyKey) {
        List<RefundRecord> rows = jdbc.query(
                "SELECT r.*, o.scene AS order_scene, o.bill_id AS order_bill_id "
                        + "FROM payment_refund r LEFT JOIN payment_order o ON o.out_trade_no = r.out_trade_no "
                        + "WHERE r.tenant_id = ? AND r.idempotency_key = ?",
                REFUND_MAPPER,
                tenantId,
                idempotencyKey);
        return rows.stream().findFirst();
    }

    public List<RefundRecord> listByOrder(long tenantId, String outTradeNo) {
        return jdbc.query(
                "SELECT r.*, o.scene AS order_scene, o.bill_id AS order_bill_id "
                        + "FROM payment_refund r LEFT JOIN payment_order o ON o.out_trade_no = r.out_trade_no "
                        + "WHERE r.tenant_id = ? AND r.out_trade_no = ? ORDER BY r.id DESC",
                REFUND_MAPPER,
                tenantId,
                outTradeNo);
    }

    public List<RefundRecord> listByStatus(String status, int limit) {
        return jdbc.query(
                "SELECT r.*, o.scene AS order_scene, o.bill_id AS order_bill_id "
                        + "FROM payment_refund r LEFT JOIN payment_order o ON o.out_trade_no = r.out_trade_no "
                        + "WHERE r.status = ? ORDER BY r.id ASC LIMIT ?",
                REFUND_MAPPER,
                status,
                Math.min(Math.max(limit, 1), 200));
    }

    private void releaseOrderReservation(long tenantId, String outTradeNo, long amountCent) {
        jdbc.update(
                "UPDATE payment_order SET refunding_cent = GREATEST(refunding_cent - ?, 0) "
                        + "WHERE tenant_id = ? AND out_trade_no = ?",
                amountCent,
                tenantId,
                outTradeNo);
    }

    private static long generatedId(KeyHolder keys) {
        for (java.util.Map<String, Object> key : keys.getKeyList()) {
            for (java.util.Map.Entry<String, Object> entry : key.entrySet()) {
                if ("id".equalsIgnoreCase(entry.getKey()) && entry.getValue() instanceof Number number) {
                    return number.longValue();
                }
            }
        }
        return keys.getKeyList().stream()
                .flatMap(key -> key.values().stream())
                .filter(Number.class::isInstance)
                .map(Number.class::cast)
                .findFirst()
                .map(Number::longValue)
                .orElse(0L);
    }

    private static String newOutRefundNo() {
        return "R"
                + LocalDateTime.now().format(java.time.format.DateTimeFormatter.ofPattern("yyyyMMddHHmmssSSS"))
                + java.util.UUID.randomUUID().toString().replace("-", "").substring(0, 8);
    }

    private static String truncate(String value) {
        if (value == null) {
            return null;
        }
        return value.length() <= ERROR_LEN ? value : value.substring(0, ERROR_LEN);
    }

    private static Instant toInstant(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toInstant();
    }

    private static final org.springframework.jdbc.core.RowMapper<RefundRecord> REFUND_MAPPER =
            (rs, i) -> new RefundRecord(
                    rs.getLong("id"),
                    rs.getLong("tenant_id"),
                    rs.getString("out_trade_no"),
                    rs.getString("out_refund_no"),
                    rs.getString("channel"),
                    rs.getLong("amount_cent"),
                    rs.getLong("total_cent"),
                    rs.getString("status"),
                    rs.getString("channel_refund_no"),
                    rs.getString("error_msg"),
                    rs.getInt("attempts"),
                    toInstant(rs.getTimestamp("next_retry_at")),
                    rs.getBoolean("local_done"),
                    rs.getString("idempotency_key"),
                    rs.getString("order_scene"),
                    rs.getObject("order_bill_id", Long.class),
                    rs.getString("reason"));

    private record RefundOrderRow(
            long id,
            long amountCent,
            long refundCent,
            long refundingCent,
            String status,
            String scene,
            String channel,
            Long billId) {}

    /**
     * 退款单快照。scene/billId 不落 payment_refund，查询单条时由调用方补订单信息。
     */
    public record RefundRecord(
            long id,
            long tenantId,
            String outTradeNo,
            String outRefundNo,
            String channel,
            long amountCent,
            long totalCent,
            String status,
            String channelRefundNo,
            String errorMsg,
            int attempts,
            Instant nextRetryAt,
            boolean localDone,
            String idempotencyKey,
            String scene,
            Long billId,
            String reason) {}
}
