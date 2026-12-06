package com.faqplatform.billing.service;

import com.faqplatform.billing.config.BillingProperties;
import com.faqplatform.core.exception.BizException;
import com.faqplatform.core.exception.ErrorCode;
import com.faqplatform.core.spi.PaymentGateway;
import java.security.SecureRandom;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.transaction.annotation.Transactional;

/**
 * 下单、查单、回调与核销。
 *
 * <p>所有通道最终都汇到 {@link #settle}：先 CAS 把 PENDING 改 PAID，只有改成功的那一次才入账，
 * 因此「微信重复回调」「运营重复点核销」「用户点两次同步」都不会重复加钱。</p>
 */
public class PaymentService {

    private static final Logger log = LoggerFactory.getLogger(PaymentService.class);

    private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyyMMddHHmmssSSS");

    private static final SecureRandom RANDOM = new SecureRandom();

    private static final RowMapper<OrderRow> ORDER_MAPPER = (rs, i) -> new OrderRow(
            rs.getLong("id"),
            rs.getLong("tenant_id"),
            rs.getString("scene"),
            rs.getString("plan_code"),
            rs.getInt("period_months"),
            rs.getString("channel"),
            rs.getLong("amount_cent"),
            rs.getString("status"),
            rs.getString("out_trade_no"),
            rs.getString("channel_trade_no"),
            rs.getString("pay_url"),
            rs.getTimestamp("expire_at") == null
                    ? null
                    : rs.getTimestamp("expire_at").toInstant(),
            rs.getTimestamp("paid_at") == null
                    ? null
                    : rs.getTimestamp("paid_at").toInstant(),
            rs.getLong("refund_cent"),
            rs.getTimestamp("refunded_at") == null
                    ? null
                    : rs.getTimestamp("refunded_at").toInstant(),
            rs.getObject("bill_id") == null ? null : rs.getLong("bill_id"));

    private final JdbcTemplate jdbc;

    private final BillingService billing;

    private final BillingProperties properties;

    private final Map<String, PaymentGateway> gateways;

    private final List<PaymentGateway> availableGateways;

    public PaymentService(
            JdbcTemplate jdbc, BillingService billing, BillingProperties properties, List<PaymentGateway> gateways) {
        this.jdbc = jdbc;
        this.billing = billing;
        this.properties = properties;
        this.availableGateways = gateways;
        this.gateways = new LinkedHashMap<>();
        gateways.forEach(g -> this.gateways.put(g.channel(), g));
    }

    public List<String> channels() {
        return gateways.values().stream()
                .filter(PaymentGateway::available)
                .map(PaymentGateway::channel)
                .toList();
    }

    public OrderView createRecharge(long tenantId, long amountCent, String channel) {
        if (amountCent < 100 || amountCent > 100_000_000L) {
            throw new BizException(ErrorCode.PARAM_INVALID, "充值金额需在 1 元到 100 万元之间");
        }
        return create(tenantId, "RECHARGE", null, 1, amountCent, channel, "账户充值", null);
    }

    public OrderView createSubscribe(long tenantId, String planCode, int months, String channel) {
        BillingService.PlanView plan =
                billing.plan(planCode).orElseThrow(() -> new BizException(ErrorCode.PARAM_INVALID, "套餐不存在"));
        if (!"TIME".equals(plan.billingMode())) {
            throw new BizException(ErrorCode.BIL_PLAN_UNSUPPORTED, "按量付费套餐无需订阅，请直接充值");
        }
        if (plan.priceCent() <= 0) {
            throw new BizException(ErrorCode.BIL_PLAN_UNSUPPORTED, "该套餐不支持自助下单");
        }
        int m = Math.min(Math.max(months, 1), 36);
        return create(
                tenantId,
                "SUBSCRIBE",
                plan.code(),
                m,
                plan.priceCent() * m,
                channel,
                plan.name() + " 订阅 " + m + " 个月",
                null);
    }

    /** 账单在线支付：只允许支付本租户未结清账单，金额为剩余未付部分。 */
    public OrderView createBillPayment(long tenantId, long billId, String channel) {
        List<BillRef> rows = jdbc.query(
                "SELECT period, amount_cent, paid_cent, status FROM bill WHERE id = ? AND tenant_id = ?",
                (rs, i) -> new BillRef(
                        rs.getString("period"),
                        rs.getLong("amount_cent"),
                        rs.getLong("paid_cent"),
                        rs.getString("status")),
                billId,
                tenantId);
        BillRef bill = rows.stream().findFirst().orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "账单不存在"));
        if (!"ISSUED".equals(bill.status()) && !"PARTIAL".equals(bill.status())) {
            throw new BizException(ErrorCode.PARAM_INVALID, "账单状态为 " + bill.status() + "，无需支付");
        }
        long remaining = Math.max(0L, bill.amountCent() - bill.paidCent());
        if (remaining <= 0) {
            throw new BizException(ErrorCode.PARAM_INVALID, "账单已结清");
        }
        return create(tenantId, "BILL", null, 1, remaining, channel, "账单 " + bill.period() + " 支付", billId);
    }

    private OrderView create(
            long tenantId,
            String scene,
            String planCode,
            int months,
            long amountCent,
            String channel,
            String subject,
            Long billId) {
        PaymentGateway gateway = gateway(channel);
        if ("MOCK".equals(gateway.channel()) && !properties.mockEnabled()) {
            throw new BizException(ErrorCode.NOT_FOUND, "沙箱支付未开启");
        }
        String outTradeNo = newOutTradeNo();
        LocalDateTime expireAt = LocalDateTime.now().plus(properties.orderTtl());
        String notifyBase = properties.payBaseUrl();
        String notifyUrl = notifyBase.isBlank() ? null : notifyBase + "/api/v1/pay/notify/" + gateway.channel();
        // 先落本地订单，再调渠道：避免渠道已下单而本地没有记录；渠道失败则置 FAILED 留痕。
        jdbc.update(
                "INSERT INTO payment_order (tenant_id, scene, plan_code, period_months, channel, amount_cent, status, "
                        + "out_trade_no, channel_trade_no, pay_url, expire_at, bill_id) "
                        + "VALUES (?, ?, ?, ?, ?, ?, 'PENDING', ?, NULL, NULL, ?, ?)",
                tenantId,
                scene,
                planCode,
                months,
                gateway.channel(),
                amountCent,
                outTradeNo,
                Timestamp.valueOf(expireAt),
                billId);
        try {
            PaymentGateway.CreateResult result =
                    gateway.create(new PaymentGateway.CreateRequest(outTradeNo, amountCent, subject, notifyUrl));
            jdbc.update(
                    "UPDATE payment_order SET channel_trade_no = ?, pay_url = ? "
                            + "WHERE out_trade_no = ? AND status = 'PENDING'",
                    result.channelTradeNo(),
                    result.payUrl(),
                    outTradeNo);
        } catch (RuntimeException ex) {
            jdbc.update(
                    "UPDATE payment_order SET status = 'FAILED' WHERE out_trade_no = ? AND status = 'PENDING'",
                    outTradeNo);
            log.warn("支付渠道下单失败，订单 {} 已置 FAILED：{}", outTradeNo, ex.getMessage());
            throw ex;
        }
        return find(tenantId, outTradeNo).orElseThrow();
    }

    public Optional<OrderView> find(long tenantId, String outTradeNo) {
        List<OrderRow> rows = jdbc.query(
                "SELECT * FROM payment_order WHERE tenant_id = ? AND out_trade_no = ?",
                ORDER_MAPPER,
                tenantId,
                outTradeNo);
        return rows.stream().findFirst().map(this::toView);
    }

    /** 用户点「我已完成支付」：主动查单，查到已付就入账。 */
    public OrderView sync(long tenantId, String outTradeNo) {
        OrderRow order = requireOrder(tenantId, outTradeNo);
        if ("PENDING".equals(order.status()) || "CLOSED".equals(order.status())) {
            PaymentGateway gateway = gateways.get(order.channel());
            if (gateway != null) {
                PaymentGateway.QueryResult q = gateway.query(outTradeNo);
                if (q.paid() && q.amountCent() > 0 && q.amountCent() != order.amountCent()) {
                    log.warn("订单 {} 查单金额不一致：应付 {}，实付 {}", outTradeNo, order.amountCent(), q.amountCent());
                } else if (q.paid()) {
                    settle(order, q.channelTradeNo(), "QUERY");
                }
            }
        }
        return find(tenantId, outTradeNo).orElseThrow();
    }

    /**
     * 补偿回调丢失：扫创建超过 {@code olderThanMinutes} 的 PENDING 单主动查单。
     *
     * <p>单笔失败只记日志，不阻断同批其它订单；返回本次由 PENDING 转为 PAID 的笔数。</p>
     */
    public int syncStalePending(int olderThanMinutes, int limit) {
        LocalDateTime cutoff = LocalDateTime.now().minusMinutes(Math.max(olderThanMinutes, 1));
        List<PendingRef> rows = jdbc.query(
                "SELECT tenant_id, out_trade_no, channel FROM payment_order "
                        + "WHERE status = 'PENDING' AND created_at < ? ORDER BY id LIMIT ?",
                (rs, i) -> new PendingRef(rs.getLong(1), rs.getString(2), rs.getString(3)),
                Timestamp.valueOf(cutoff),
                Math.min(Math.max(limit, 1), 200));
        int paid = 0;
        for (PendingRef row : rows) {
            try {
                if ("PAID".equals(sync(row.tenantId(), row.outTradeNo()).status())) {
                    paid++;
                }
            } catch (RuntimeException ex) {
                log.warn("订单 {} 补偿查单失败：{}", row.outTradeNo(), ex.getMessage());
            }
        }
        if (paid > 0) {
            log.info("补偿查单完成：扫描 {} 笔，入账 {} 笔", rows.size(), paid);
        }
        return paid;
    }

    /** 关闭已过期仍挂起的订单，返回关闭笔数。先关渠道，渠道确认后才改本地状态。 */
    public int closeExpired() {
        List<PendingRef> rows = jdbc.query(
                "SELECT tenant_id, out_trade_no, channel FROM payment_order "
                        + "WHERE status = 'PENDING' AND expire_at IS NOT NULL AND expire_at < ? ORDER BY id LIMIT 200",
                (rs, i) -> new PendingRef(rs.getLong(1), rs.getString(2), rs.getString(3)),
                Timestamp.valueOf(LocalDateTime.now()));
        int closed = 0;
        for (PendingRef row : rows) {
            PaymentGateway gateway = gateways.get(row.channel());
            if (gateway != null) {
                try {
                    if (!gateway.close(row.outTradeNo())) {
                        log.warn("渠道未确认关闭，订单 {} 保持 PENDING", row.outTradeNo());
                        continue;
                    }
                } catch (RuntimeException ex) {
                    log.warn("关闭渠道订单 {} 失败，保持 PENDING：{}", row.outTradeNo(), ex.getMessage());
                    continue;
                }
            }
            int updated = jdbc.update(
                    "UPDATE payment_order SET status = 'CLOSED' "
                            + "WHERE out_trade_no = ? AND status = 'PENDING' AND expire_at IS NOT NULL AND expire_at < ?",
                    row.outTradeNo(),
                    Timestamp.valueOf(LocalDateTime.now()));
            closed += updated;
        }
        if (closed > 0) {
            log.info("关闭过期支付订单 {} 笔", closed);
        }
        return closed;
    }

    /**
     * 每日对账：订单、流水两边的缺口计数。
     *
     * <p>只读统计，不改账；出现非零时由运维按输出单号人工核，避免自动补账写错方向。</p>
     */
    public ReconcileReport reconcile() {
        int rechargeMissingLedger =
                count("SELECT COUNT(1) FROM payment_order o WHERE o.status = 'PAID' AND o.scene = 'RECHARGE' "
                        + "AND NOT EXISTS (SELECT 1 FROM ledger_entry l WHERE l.idempotency_key = o.out_trade_no)");
        int subscribeMissingLedger = count(
                "SELECT COUNT(1) FROM payment_order o WHERE o.status = 'PAID' AND o.scene = 'SUBSCRIBE' "
                        + "AND NOT EXISTS (SELECT 1 FROM ledger_entry l WHERE l.idempotency_key = CONCAT('sub:', o.out_trade_no))");
        int ledgerWithoutOrder = count(
                "SELECT COUNT(1) FROM ledger_entry l WHERE l.type = 'RECHARGE' AND l.ref_type = 'ORDER' "
                        + "AND NOT EXISTS (SELECT 1 FROM payment_order o WHERE o.out_trade_no = l.ref_id AND o.status = 'PAID')");
        int expiredPending = count("SELECT COUNT(1) FROM payment_order "
                + "WHERE status = 'PENDING' AND expire_at IS NOT NULL AND expire_at < CURRENT_TIMESTAMP");
        return new ReconcileReport(rechargeMissingLedger, subscribeMissingLedger, ledgerWithoutOrder, expiredPending);
    }

    private int count(String sql) {
        Integer value = jdbc.queryForObject(sql, Integer.class);
        return value == null ? 0 : value;
    }

    /**
     * 平台收入视图：按入账时间统计已支付充值/订阅，按开票时间统计账单应收与实收。
     *
     * <p>以 {@code payment_order} 与 {@code bill} 为唯一口径，不另建收入表，避免两套账。
     * 订阅订单支付后不增余额，收入体现在这里而不是余额流水。</p>
     */
    public RevenueSummary revenue(LocalDate from, LocalDate to) {
        Timestamp start = Timestamp.valueOf(from.atStartOfDay());
        Timestamp end = Timestamp.valueOf(to.plusDays(1).atStartOfDay());
        long recharge = queryLong(
                "SELECT COALESCE(SUM(amount_cent),0) FROM payment_order "
                        + "WHERE status = 'PAID' AND scene = 'RECHARGE' AND paid_at >= ? AND paid_at < ?",
                start,
                end);
        long subscription = queryLong(
                "SELECT COALESCE(SUM(amount_cent),0) FROM payment_order "
                        + "WHERE status = 'PAID' AND scene = 'SUBSCRIBE' AND paid_at >= ? AND paid_at < ?",
                start,
                end);
        long issued = queryLong(
                "SELECT COALESCE(SUM(amount_cent),0) FROM bill WHERE issued_at >= ? AND issued_at < ?", start, end);
        long paid = queryLong(
                "SELECT COALESCE(SUM(paid_cent),0) FROM bill WHERE issued_at >= ? AND issued_at < ?", start, end);
        long outstanding = queryLong(
                "SELECT COALESCE(SUM(amount_cent - paid_cent),0) FROM bill WHERE status IN ('ISSUED','PARTIAL')");
        List<PlanCount> active = jdbc.query(
                "SELECT plan_code, COUNT(1) AS cnt FROM subscription "
                        + "WHERE deleted = 0 AND status IN ('TRIAL','ACTIVE','PAST_DUE') GROUP BY plan_code ORDER BY cnt DESC",
                (rs, i) -> new PlanCount(rs.getString("plan_code"), rs.getLong("cnt")));
        return new RevenueSummary(from, to, recharge, subscription, issued, paid, outstanding, active);
    }

    private long queryLong(String sql, Object... args) {
        Long value = jdbc.queryForObject(sql, Long.class, args);
        return value == null ? 0L : value;
    }

    private record PendingRef(long tenantId, String outTradeNo, String channel) {}

    public record RevenueSummary(
            LocalDate from,
            LocalDate to,
            long rechargeCent,
            long subscriptionCent,
            long billIssuedCent,
            long billPaidCent,
            long billOutstandingCent,
            List<PlanCount> activeSubscriptions) {}

    public record PlanCount(String planCode, long count) {}

    /**
     * 渠道回调入口。返回体由渠道协议决定，控制器只认 {@code true} 代表「已处理，请停止重试」。
     */
    @Transactional
    public boolean notify(String channel, Map<String, String> headers, String body) {
        if ("MOCK".equalsIgnoreCase(channel)) {
            log.warn("拒绝公开 MOCK 回调：沙箱支付只能通过租户内 mock-pay 入口完成");
            return false;
        }
        PaymentGateway gateway = gateways.get(channel);
        if (gateway == null) {
            log.warn("未知支付通道回调: {}", channel);
            return false;
        }
        PaymentGateway.NotifyResult result = gateway.verifyNotify(headers, body);
        Long logId = insertNotifyLog(channel, result.outTradeNo(), body, result.verified(), false, result.message());
        if (!result.verified()) {
            return false;
        }
        List<OrderRow> rows =
                jdbc.query("SELECT * FROM payment_order WHERE out_trade_no = ?", ORDER_MAPPER, result.outTradeNo());
        if (rows.isEmpty()) {
            updateNotifyLog(logId, false, "订单不存在");
            return false;
        }
        OrderRow order = rows.get(0);
        if (!result.paid()) {
            updateNotifyLog(logId, true, null);
            return true;
        }
        if (result.amountCent() <= 0 || result.amountCent() != order.amountCent()) {
            log.warn("回调金额不一致，拒绝入账：{} 应付 {} 实付 {}", order.outTradeNo(), order.amountCent(), result.amountCent());
            updateNotifyLog(logId, false, "金额不一致");
            return false;
        }
        settle(order, result.channelTradeNo(), "NOTIFY");
        updateNotifyLog(logId, true, null);
        return true;
    }

    /**
     * 开发环境沙箱支付：只允许当前租户自己的 MOCK 订单，金额以订单为准，不走公开回调。
     */
    @Transactional
    public OrderView settleMockOrder(long tenantId, String outTradeNo) {
        if (!properties.mockEnabled()) {
            throw new BizException(ErrorCode.NOT_FOUND, "沙箱支付未开启");
        }
        OrderRow order = requireOrder(tenantId, outTradeNo);
        if (!"MOCK".equals(order.channel())) {
            throw new BizException(ErrorCode.PARAM_INVALID, "该订单不是沙箱通道");
        }
        if (!"PENDING".equals(order.status()) && !"CLOSED".equals(order.status())) {
            return find(tenantId, outTradeNo).orElseThrow();
        }
        settle(order, "MOCK-" + outTradeNo, "MOCK");
        return find(tenantId, outTradeNo).orElseThrow();
    }

    /** 平台运营线下核销：金额以订单为准，渠道单号记 {@code MANUAL-<订单号>}。 */
    @Transactional
    public OrderView confirmManual(String outTradeNo, String operator) {
        List<OrderRow> rows =
                jdbc.query("SELECT * FROM payment_order WHERE out_trade_no = ?", ORDER_MAPPER, outTradeNo);
        OrderRow order = rows.stream().findFirst().orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "订单不存在"));
        if (!"PENDING".equals(order.status()) && !"CLOSED".equals(order.status())) {
            throw new BizException(ErrorCode.PARAM_INVALID, "订单状态为 " + order.status() + "，不能核销");
        }
        settle(order, "MANUAL-" + outTradeNo, "MANUAL");
        jdbc.update(
                "INSERT INTO payment_notify_log (channel, out_trade_no, body, signature_ok, processed, error_msg) "
                        + "VALUES ('MANUAL', ?, ?, 1, 1, ?)",
                outTradeNo,
                "operator=" + operator,
                "线下核销");
        return jdbc.query("SELECT * FROM payment_order WHERE out_trade_no = ?", ORDER_MAPPER, outTradeNo).stream()
                .findFirst()
                .map(this::toView)
                .orElseThrow();
    }

    /**
     * 平台退款：先校验可退金额与余额/账单状态，再调渠道，最后回退本地账。
     *
     * <p>订阅订单退款涉及套餐周期，交由运营线下处理；充值、账单在线支付支持原路退款。
     * 渠道退款成功但本地回退失败时，退款单置 FAILED 并保留错误信息，由人工对账处理，避免把已退的钱再退一次。</p>
     */
    public RefundView refund(long tenantId, String outTradeNo, long amountCent, String reason, String operator) {
        OrderRow order = requireOrder(tenantId, outTradeNo);
        if (!"PAID".equals(order.status()) && !"PARTIAL_REFUND".equals(order.status())) {
            throw new BizException(ErrorCode.PARAM_INVALID, "订单状态为 " + order.status() + "，不能退款");
        }
        if ("SUBSCRIBE".equals(order.scene())) {
            throw new BizException(ErrorCode.PARAM_INVALID, "订阅退款需运营线下处理");
        }
        long refundable = order.amountCent() - order.refundCent();
        if (amountCent <= 0 || amountCent > refundable) {
            throw new BizException(ErrorCode.PARAM_INVALID, "退款金额需在 1 到 " + refundable + " 分之间");
        }
        if ("RECHARGE".equals(order.scene()) && billing.balance(tenantId) < amountCent) {
            throw new BizException(
                    ErrorCode.BIL_BALANCE_INSUFFICIENT,
                    "余额不足，无法退款：需 " + amountCent + " 分，当前 " + billing.balance(tenantId) + " 分");
        }
        if ("BILL".equals(order.scene())) {
            Long paid = jdbc.queryForObject(
                    "SELECT paid_cent FROM bill WHERE id = ? AND tenant_id = ?", Long.class, order.billId(), tenantId);
            if (paid == null || paid < amountCent) {
                throw new BizException(ErrorCode.PARAM_INVALID, "账单已退金额超过当前已付，不能退款");
            }
        }
        String outRefundNo = newOutRefundNo();
        jdbc.update(
                "INSERT INTO payment_refund (tenant_id, out_trade_no, out_refund_no, channel, amount_cent, total_cent, "
                        + "reason, status, operator) VALUES (?, ?, ?, ?, ?, ?, ?, 'PENDING', ?)",
                tenantId,
                outTradeNo,
                outRefundNo,
                order.channel(),
                amountCent,
                order.amountCent(),
                reason,
                operator);
        PaymentGateway gateway = gateways.get(order.channel());
        if (gateway == null) {
            failRefund(outRefundNo, "支付通道不存在");
            throw new BizException(ErrorCode.PARAM_INVALID, "支付通道不存在，不能退款");
        }
        PaymentGateway.RefundResult result;
        try {
            result = gateway.refund(
                    new PaymentGateway.RefundRequest(outTradeNo, outRefundNo, amountCent, order.amountCent(), reason));
        } catch (RuntimeException ex) {
            failRefund(outRefundNo, ex.getMessage());
            throw ex;
        }
        if (!result.success()) {
            failRefund(outRefundNo, result.message());
            throw new BizException(ErrorCode.PARAM_INVALID, "渠道退款失败：" + result.message());
        }
        try {
            if ("BILL".equals(order.scene())) {
                long reversed = billing.reverseBillPayment(tenantId, order.billId(), amountCent);
                if (reversed < amountCent) {
                    billing.credit(
                            tenantId,
                            amountCent - reversed,
                            "refund-over:" + outRefundNo,
                            "ORDER",
                            outTradeNo,
                            "账单可退金额不足，差额退回余额");
                }
            } else {
                billing.refundBalance(tenantId, amountCent, "refund:" + outRefundNo, outTradeNo, reason);
            }
            long refunded = order.refundCent() + amountCent;
            jdbc.update(
                    "UPDATE payment_order SET refund_cent = ?, status = ?, refunded_at = CURRENT_TIMESTAMP "
                            + "WHERE out_trade_no = ? AND tenant_id = ?",
                    refunded,
                    refunded >= order.amountCent() ? "REFUNDED" : "PARTIAL_REFUND",
                    outTradeNo,
                    tenantId);
            jdbc.update(
                    "UPDATE payment_refund SET status = 'SUCCESS', channel_refund_no = ? WHERE out_refund_no = ?",
                    result.channelRefundNo(),
                    outRefundNo);
        } catch (RuntimeException ex) {
            failRefund(outRefundNo, "渠道已退款，本地回退失败：" + ex.getMessage());
            log.error("退款 {} 渠道已受理但本地回退失败，需人工对账：{}", outRefundNo, ex.getMessage());
            throw ex;
        }
        log.info("订单 {} 退款 {} 分完成，退款单 {}", outTradeNo, amountCent, outRefundNo);
        return new RefundView(
                outRefundNo,
                outTradeNo,
                order.channel(),
                amountCent,
                order.amountCent(),
                "SUCCESS",
                result.channelRefundNo());
    }

    private void failRefund(String outRefundNo, String message) {
        jdbc.update(
                "UPDATE payment_refund SET status = 'FAILED', error_msg = ? WHERE out_refund_no = ?",
                message != null && message.length() > 250 ? message.substring(0, 250) : message,
                outRefundNo);
    }

    public List<RefundView> refunds(long tenantId, String outTradeNo) {
        return jdbc.query(
                "SELECT out_refund_no, out_trade_no, channel, amount_cent, total_cent, status, channel_refund_no "
                        + "FROM payment_refund WHERE tenant_id = ? AND out_trade_no = ? ORDER BY id DESC",
                (rs, i) -> new RefundView(
                        rs.getString("out_refund_no"),
                        rs.getString("out_trade_no"),
                        rs.getString("channel"),
                        rs.getLong("amount_cent"),
                        rs.getLong("total_cent"),
                        rs.getString("status"),
                        rs.getString("channel_refund_no")),
                tenantId,
                outTradeNo);
    }

    public RefundView refundByPlatform(String outTradeNo, long amountCent, String reason, String operator) {
        OrderRow order =
                jdbc.query("SELECT * FROM payment_order WHERE out_trade_no = ?", ORDER_MAPPER, outTradeNo).stream()
                        .findFirst()
                        .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "订单不存在"));
        return refund(order.tenantId(), outTradeNo, amountCent, reason, operator);
    }

    public List<RefundView> refundsByPlatform(String outTradeNo) {
        return jdbc.query(
                "SELECT out_refund_no, out_trade_no, channel, amount_cent, total_cent, status, channel_refund_no "
                        + "FROM payment_refund WHERE out_trade_no = ? ORDER BY id DESC",
                (rs, i) -> new RefundView(
                        rs.getString("out_refund_no"),
                        rs.getString("out_trade_no"),
                        rs.getString("channel"),
                        rs.getLong("amount_cent"),
                        rs.getLong("total_cent"),
                        rs.getString("status"),
                        rs.getString("channel_refund_no")),
                outTradeNo);
    }

    /**
     * 唯一入账口。CAS 失败说明已被别的路径处理过，直接返回 false。
     */
    private boolean settle(OrderRow order, String channelTradeNo, String source) {
        boolean late = "CLOSED".equals(order.status());
        int rows = jdbc.update(
                "UPDATE payment_order SET late_paid = ?, status = 'PAID', paid_at = CURRENT_TIMESTAMP, "
                        + "channel_trade_no = ? WHERE out_trade_no = ? AND status IN ('PENDING','CLOSED')",
                late,
                channelTradeNo,
                order.outTradeNo());
        if (rows == 0) {
            log.info("订单 {} 已处理过，忽略重复入账（来源 {}）", order.outTradeNo(), source);
            return false;
        }
        if ("BILL".equals(order.scene())) {
            billing.settleBillPayment(order.tenantId(), order.billId(), order.amountCent(), order.outTradeNo());
        } else if ("SUBSCRIBE".equals(order.scene())) {
            BillingService.PlanView plan = billing.plan(order.planCode())
                    .orElseThrow(() -> new BizException(ErrorCode.BIL_PLAN_UNSUPPORTED, "订单套餐已下架"));
            billing.activate(order.tenantId(), plan, order.periodMonths());
            Integer booked = jdbc.queryForObject(
                    "SELECT COUNT(1) FROM ledger_entry WHERE idempotency_key = ?",
                    Integer.class,
                    "sub:" + order.outTradeNo());
            if (booked == null || booked == 0) {
                jdbc.update(
                        "INSERT INTO ledger_entry (tenant_id, type, amount_cent, balance_after_cent, ref_type, ref_id, "
                                + "idempotency_key, remark) VALUES (?, 'ADJUST', 0, ?, 'ORDER', ?, ?, ?)",
                        order.tenantId(),
                        billing.balance(order.tenantId()),
                        order.outTradeNo(),
                        "sub:" + order.outTradeNo(),
                        "订阅 " + plan.code() + " " + order.periodMonths() + " 个月");
            }
        } else {
            billing.credit(
                    order.tenantId(), order.amountCent(), order.outTradeNo(), "ORDER", order.outTradeNo(), "在线充值");
        }
        if (!"BILL".equals(order.scene())) {
            billing.markBillPaid(order.tenantId(), order.billId());
        }
        log.info("订单 {} 入账完成：{} 分，来源 {}", order.outTradeNo(), order.amountCent(), source);
        return true;
    }

    private OrderRow requireOrder(long tenantId, String outTradeNo) {
        return jdbc
                .query(
                        "SELECT * FROM payment_order WHERE tenant_id = ? AND out_trade_no = ?",
                        ORDER_MAPPER,
                        tenantId,
                        outTradeNo)
                .stream()
                .findFirst()
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "订单不存在"));
    }

    private PaymentGateway gateway(String channel) {
        PaymentGateway gateway =
                gateways.get(channel == null ? "" : channel.trim().toUpperCase());
        if (gateway == null) {
            throw new BizException(ErrorCode.PARAM_INVALID, "支付通道未接入：" + channel);
        }
        if (!gateway.available()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "支付通道未配置或未启用：" + channel);
        }
        return gateway;
    }

    private Long insertNotifyLog(
            String channel, String outTradeNo, String body, boolean verified, boolean processed, String error) {
        org.springframework.jdbc.support.GeneratedKeyHolder keys =
                new org.springframework.jdbc.support.GeneratedKeyHolder();
        String sql = "INSERT INTO payment_notify_log (channel, out_trade_no, body, signature_ok, processed, error_msg) "
                + "VALUES (?, ?, ?, ?, ?, ?)";
        jdbc.update(
                connection -> {
                    var ps = connection.prepareStatement(sql, new String[] {"id"});
                    ps.setString(1, channel);
                    ps.setString(2, outTradeNo == null ? "" : outTradeNo);
                    ps.setString(3, body != null && body.length() > 4000 ? body.substring(0, 4000) : body);
                    ps.setBoolean(4, verified);
                    ps.setBoolean(5, processed);
                    ps.setString(6, error);
                    return ps;
                },
                keys);
        Number key = keys.getKey();
        return key == null ? 0L : key.longValue();
    }

    private void updateNotifyLog(Long id, boolean processed, String error) {
        jdbc.update(
                "UPDATE payment_notify_log SET processed = ?, error_msg = ? WHERE id = ?",
                processed,
                error != null && error.length() > 250 ? error.substring(0, 250) : error,
                id);
    }

    private OrderView toView(OrderRow row) {
        String subject =
                switch (row.scene()) {
                    case "SUBSCRIBE" -> "套餐订阅";
                    case "BILL" -> "账单支付";
                    default -> "账户充值";
                };
        return new OrderView(
                row.outTradeNo(),
                row.scene(),
                row.planCode(),
                row.periodMonths(),
                row.channel(),
                row.amountCent(),
                row.status(),
                row.payUrl(),
                row.expireAt(),
                row.paidAt(),
                row.refundCent(),
                row.refundedAt(),
                subject,
                "MANUAL".equals(row.channel()) ? properties.manual() : null);
    }

    private record BillRef(String period, long amountCent, long paidCent, String status) {}

    private static String newOutTradeNo() {
        return "P" + LocalDateTime.now().format(TS) + String.format("%04d", RANDOM.nextInt(10000));
    }

    private static String newOutRefundNo() {
        return "R" + LocalDateTime.now().format(TS) + String.format("%04d", RANDOM.nextInt(10000));
    }

    private record OrderRow(
            long id,
            long tenantId,
            String scene,
            String planCode,
            int periodMonths,
            String channel,
            long amountCent,
            String status,
            String outTradeNo,
            String channelTradeNo,
            String payUrl,
            Instant expireAt,
            Instant paidAt,
            long refundCent,
            Instant refundedAt,
            Long billId) {}

    /**
     * @param manual 人工通道才有对公信息，前端据此渲染转账指引
     */
    public record OrderView(
            String outTradeNo,
            String scene,
            String planCode,
            int periodMonths,
            String channel,
            long amountCent,
            String status,
            String payUrl,
            Instant expireAt,
            Instant paidAt,
            long refundCent,
            Instant refundedAt,
            String subject,
            BillingProperties.Manual manual) {}

    public record RefundView(
            String outRefundNo,
            String outTradeNo,
            String channel,
            long amountCent,
            long totalCent,
            String status,
            String channelRefundNo) {}

    /**
     * @param rechargeMissingLedger 已付充值单缺余额流水
     * @param subscribeMissingLedger 已付订阅单缺零额流水
     * @param ledgerWithoutOrder     余额流水找不到对应已付订单
     * @param expiredPending         已过期仍为 PENDING 的订单
     */
    public record ReconcileReport(
            int rechargeMissingLedger, int subscribeMissingLedger, int ledgerWithoutOrder, int expiredPending) {

        public boolean healthy() {
            return rechargeMissingLedger == 0
                    && subscribeMissingLedger == 0
                    && ledgerWithoutOrder == 0
                    && expiredPending == 0;
        }
    }
}
