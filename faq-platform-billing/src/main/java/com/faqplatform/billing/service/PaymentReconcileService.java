package com.faqplatform.billing.service;

import com.faqplatform.core.exception.BizException;
import com.faqplatform.core.exception.ErrorCode;
import com.faqplatform.core.spi.PaymentGateway;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 渠道对账：拿本地订单逐笔查渠道，差异落到 {@code payment_reconcile_diff}。
 *
 * <p>只记录、不自动补账。渠道查单失败也留一条 {@code QUERY_FAILED}，避免“没查到”被误认为一致；
 * 运营确认后把差异置 RESOLVED/IGNORED。</p>
 */
public class PaymentReconcileService {

    private static final Logger log = LoggerFactory.getLogger(PaymentReconcileService.class);

    private final JdbcTemplate jdbc;

    private final Map<String, PaymentGateway> gateways;

    public PaymentReconcileService(JdbcTemplate jdbc, List<PaymentGateway> gateways) {
        this.jdbc = jdbc;
        this.gateways = new LinkedHashMap<>();
        gateways.forEach(g -> this.gateways.put(g.channel(), g));
    }

    public ReconcileSummary reconcile(LocalDate from, LocalDate to, int limit) {
        if (from.isAfter(to)) {
            throw new BizException(ErrorCode.PARAM_INVALID, "日期区间不合法");
        }
        if (from.plusDays(30).isBefore(to)) {
            throw new BizException(ErrorCode.PARAM_INVALID, "渠道对账单次最多 31 天");
        }
        List<OrderRef> orders = jdbc.query(
                "SELECT tenant_id, out_trade_no, channel, amount_cent, status, created_at FROM payment_order "
                        + "WHERE channel NOT IN ('MANUAL','MOCK') AND created_at >= ? AND created_at < ? "
                        + "ORDER BY id LIMIT ?",
                (rs, i) -> new OrderRef(
                        rs.getLong("tenant_id"),
                        rs.getString("out_trade_no"),
                        rs.getString("channel"),
                        rs.getLong("amount_cent"),
                        rs.getString("status"),
                        rs.getTimestamp("created_at").toLocalDateTime()),
                Timestamp.valueOf(from.atStartOfDay()),
                Timestamp.valueOf(to.plusDays(1).atStartOfDay()),
                Math.min(Math.max(limit, 1), 500));
        int created = 0;
        for (OrderRef order : orders) {
            PaymentGateway gateway = gateways.get(order.channel());
            if (gateway == null || !gateway.available()) {
                continue;
            }
            try {
                PaymentGateway.QueryResult result = gateway.query(order.outTradeNo());
                created += recordIfDiff(order, result);
            } catch (RuntimeException ex) {
                created += insertDiff(order, "QUERY_FAILED", "UNKNOWN", 0L, ex.getMessage());
            }
        }
        created += reconcileRefunds(from, to, limit);
        int open = countOpen();
        log.info("渠道对账完成：{} ~ {}，扫描 {} 笔，新增差异 {} 笔，当前未处理 {} 笔", from, to, orders.size(), created, open);
        return new ReconcileSummary(from, to, orders.size(), created, open);
    }

    /**
     * 退款对账只看本地状态：渠道已成功但本地未回退、或已转人工的退款单必须暴露出来，
     * 不能等运营事后翻日志。退款单号写入 {@code out_trade_no}，与订单差异共用一张表。
     */
    private int reconcileRefunds(LocalDate from, LocalDate to, int limit) {
        List<RefundRef> refunds = jdbc.query(
                "SELECT tenant_id, out_trade_no, out_refund_no, channel, amount_cent, status, created_at "
                        + "FROM payment_refund WHERE channel NOT IN ('MANUAL','MOCK') "
                        + "AND status IN ('CHANNEL_SUCCESS','MANUAL_REVIEW') "
                        + "AND created_at >= ? AND created_at < ? ORDER BY id LIMIT ?",
                (rs, i) -> new RefundRef(
                        rs.getLong("tenant_id"),
                        rs.getString("out_trade_no"),
                        rs.getString("out_refund_no"),
                        rs.getString("channel"),
                        rs.getLong("amount_cent"),
                        rs.getString("status"),
                        rs.getTimestamp("created_at").toLocalDateTime()),
                Timestamp.valueOf(from.atStartOfDay()),
                Timestamp.valueOf(to.plusDays(1).atStartOfDay()),
                Math.min(Math.max(limit, 1), 500));
        int created = 0;
        for (RefundRef refund : refunds) {
            String type = "CHANNEL_SUCCESS".equals(refund.status()) ? "REFUND_LOCAL_PENDING" : "REFUND_MANUAL_REVIEW";
            String detail = "CHANNEL_SUCCESS".equals(refund.status())
                    ? "渠道已退款但本地未完成回退，订单 " + refund.outTradeNo()
                    : "退款已转人工复核，订单 " + refund.outTradeNo();
            created += jdbc.update(
                    "INSERT INTO payment_reconcile_diff (biz_date, channel, out_trade_no, diff_type, local_status, "
                            + "channel_status, expected_cent, actual_cent, detail) VALUES (?, ?, ?, ?, ?, ?, ?, 0, ?) "
                            + "ON DUPLICATE KEY UPDATE channel_status = VALUES(channel_status), "
                            + "detail = VALUES(detail), updated_at = CURRENT_TIMESTAMP",
                    refund.createdAt().toLocalDate(),
                    refund.channel(),
                    refund.outRefundNo(),
                    type,
                    refund.status(),
                    refund.status(),
                    refund.amountCent(),
                    truncate(detail, 500));
        }
        return created;
    }

    public List<DiffView> diffs(String status, int limit) {
        return jdbc.query(
                "SELECT * FROM payment_reconcile_diff WHERE status = ? ORDER BY id DESC LIMIT ?",
                (rs, i) -> new DiffView(
                        rs.getLong("id"),
                        rs.getDate("biz_date").toLocalDate(),
                        rs.getString("channel"),
                        rs.getString("out_trade_no"),
                        rs.getString("diff_type"),
                        rs.getString("local_status"),
                        rs.getString("channel_status"),
                        rs.getLong("expected_cent"),
                        rs.getLong("actual_cent"),
                        rs.getString("detail"),
                        rs.getString("status"),
                        rs.getString("resolved_by"),
                        rs.getString("resolved_note"),
                        rs.getTimestamp("created_at").toInstant()),
                status == null || status.isBlank() ? "OPEN" : status,
                Math.min(Math.max(limit, 1), 200));
    }

    public void resolve(long id, String status, String operator, String note) {
        String target = status == null ? "" : status.toUpperCase();
        if (!"RESOLVED".equals(target) && !"IGNORED".equals(target)) {
            throw new BizException(ErrorCode.PARAM_INVALID, "差异状态只支持 RESOLVED/IGNORED");
        }
        int rows = jdbc.update(
                "UPDATE payment_reconcile_diff SET status = ?, resolved_by = ?, resolved_note = ?, "
                        + "resolved_at = CURRENT_TIMESTAMP WHERE id = ? AND status = 'OPEN'",
                target,
                operator,
                note,
                id);
        if (rows == 0) {
            throw new BizException(ErrorCode.NOT_FOUND, "差异不存在或已处理");
        }
    }

    private int recordIfDiff(OrderRef order, PaymentGateway.QueryResult result) {
        String local = order.status();
        String channel = result.state();
        if (result.paid() && result.amountCent() > 0 && result.amountCent() != order.amountCent()) {
            return insertDiff(order, "AMOUNT_MISMATCH", channel, result.amountCent(), "渠道金额与本地订单不一致");
        }
        boolean localPaid = "PAID".equals(local) || "PARTIAL_REFUND".equals(local) || "REFUNDED".equals(local);
        if (localPaid && !result.paid()) {
            return insertDiff(order, "LOCAL_PAID_CHANNEL_UNPAID", channel, result.amountCent(), result.message());
        }
        if (!localPaid && result.paid()) {
            return insertDiff(order, "LOCAL_UNPAID_CHANNEL_PAID", channel, result.amountCent(), result.message());
        }
        if ("PENDING".equals(local) && "CLOSED".equals(channel)) {
            return insertDiff(order, "LOCAL_PENDING_CHANNEL_CLOSED", channel, result.amountCent(), result.message());
        }
        return 0;
    }

    private int insertDiff(OrderRef order, String type, String channelStatus, long actualCent, String detail) {
        LocalDate bizDate = order.createdAt().toLocalDate();
        return jdbc.update(
                "INSERT INTO payment_reconcile_diff (biz_date, channel, out_trade_no, diff_type, local_status, "
                        + "channel_status, expected_cent, actual_cent, detail) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?) "
                        + "ON DUPLICATE KEY UPDATE channel_status = VALUES(channel_status), actual_cent = VALUES(actual_cent), "
                        + "detail = VALUES(detail), updated_at = CURRENT_TIMESTAMP",
                bizDate,
                order.channel(),
                order.outTradeNo(),
                type,
                order.status(),
                channelStatus,
                order.amountCent(),
                actualCent,
                truncate(detail, 500));
    }

    private int countOpen() {
        Integer value =
                jdbc.queryForObject("SELECT COUNT(1) FROM payment_reconcile_diff WHERE status = 'OPEN'", Integer.class);
        return value == null ? 0 : value;
    }

    private static String truncate(String value, int max) {
        if (value == null) {
            return null;
        }
        return value.length() <= max ? value : value.substring(0, max);
    }

    private record OrderRef(
            long tenantId,
            String outTradeNo,
            String channel,
            long amountCent,
            String status,
            LocalDateTime createdAt) {}

    private record RefundRef(
            long tenantId,
            String outTradeNo,
            String outRefundNo,
            String channel,
            long amountCent,
            String status,
            LocalDateTime createdAt) {}

    public record ReconcileSummary(LocalDate from, LocalDate to, int scanned, int created, int open) {}

    public record DiffView(
            long id,
            LocalDate bizDate,
            String channel,
            String outTradeNo,
            String diffType,
            String localStatus,
            String channelStatus,
            long expectedCent,
            long actualCent,
            String detail,
            String status,
            String resolvedBy,
            String resolvedNote,
            java.time.Instant createdAt) {}
}
