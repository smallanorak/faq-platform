package com.faqplatform.billing.service;

import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 计费提醒：订阅到期、宽限到期、账单逾期、支付失败。
 *
 * <p>只生成站内通知，不直接扣款、不停服；同一对象同一天用 dedup_key 去重。
 * 真正的扣款与降档仍由续订/到期任务执行，避免提醒任务变成第二个账务入口。</p>
 */
public class BillingNoticeService {

    private static final Logger log = LoggerFactory.getLogger(BillingNoticeService.class);

    private final JdbcTemplate jdbc;

    public BillingNoticeService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public List<NoticeView> list(long tenantId, boolean unreadOnly, int limit) {
        String sql = "SELECT * FROM billing_notice WHERE tenant_id = ? "
                + (unreadOnly ? "AND status = 'UNREAD' " : "")
                + "ORDER BY id DESC LIMIT ?";
        return jdbc.query(
                sql,
                (rs, i) -> new NoticeView(
                        rs.getLong("id"),
                        rs.getString("notice_type"),
                        rs.getString("level"),
                        rs.getString("title"),
                        rs.getString("content"),
                        rs.getString("ref_type"),
                        rs.getString("ref_id"),
                        rs.getString("status"),
                        rs.getTimestamp("created_at").toInstant(),
                        rs.getTimestamp("read_at") == null
                                ? null
                                : rs.getTimestamp("read_at").toInstant()),
                tenantId,
                Math.min(Math.max(limit, 1), 100));
    }

    public boolean markRead(long tenantId, long id) {
        return jdbc.update(
                        "UPDATE billing_notice SET status = 'READ', read_at = CURRENT_TIMESTAMP "
                                + "WHERE id = ? AND tenant_id = ? AND status = 'UNREAD'",
                        id,
                        tenantId)
                > 0;
    }

    public int scan() {
        LocalDate today = LocalDate.now();
        LocalDateTime now = LocalDateTime.now();
        int created = 0;
        created += scanExpiringSubscriptions(today, now);
        created += scanPastDueSubscriptions(today, now);
        created += scanOverdueBills(today, now);
        created += scanFailedPayments(today, now);
        if (created > 0) {
            log.info("计费提醒扫描完成：新增 {} 条", created);
        }
        return created;
    }

    private int scanExpiringSubscriptions(LocalDate today, LocalDateTime now) {
        List<NoticeSource> rows = jdbc.query(
                "SELECT tenant_id, id, plan_code, end_at FROM subscription WHERE deleted = 0 AND status = 'ACTIVE' "
                        + "AND auto_renew = 0 AND cancel_at_period_end = 0 AND end_at IS NOT NULL "
                        + "AND end_at >= ? AND end_at < ?",
                (rs, i) -> new NoticeSource(
                        rs.getLong("tenant_id"),
                        String.valueOf(rs.getLong("id")),
                        "SUBSCRIPTION",
                        "订阅 " + rs.getString("plan_code") + " 将于 "
                                + rs.getTimestamp("end_at").toLocalDateTime() + " 到期，请及时续费",
                        "SUBSCRIPTION_EXPIRING",
                        "WARN",
                        "订阅即将到期"),
                Timestamp.valueOf(now),
                Timestamp.valueOf(now.plusDays(7)));
        return insertAll(rows, today);
    }

    private int scanPastDueSubscriptions(LocalDate today, LocalDateTime now) {
        List<NoticeSource> rows = jdbc.query(
                "SELECT id, plan_code, expire_at FROM tenant WHERE deleted = 0 AND status = 'ENABLED' "
                        + "AND plan_code NOT IN ('FREE','TRIAL') AND expire_at IS NOT NULL AND expire_at <= ?",
                (rs, i) -> new NoticeSource(
                        rs.getLong("id"),
                        String.valueOf(rs.getLong("id")),
                        "TENANT",
                        "订阅 " + rs.getString("plan_code") + " 已到期，宽限期结束后将降档到 FREE",
                        "SUBSCRIPTION_PAST_DUE",
                        "URGENT",
                        "订阅已到期"),
                Timestamp.valueOf(now));
        return insertAll(rows, today);
    }

    private int scanOverdueBills(LocalDate today, LocalDateTime now) {
        List<NoticeSource> rows = jdbc.query(
                "SELECT tenant_id, id, period, amount_cent, paid_cent FROM bill "
                        + "WHERE status IN ('ISSUED','PARTIAL') AND issued_at IS NOT NULL AND issued_at < ?",
                (rs, i) -> new NoticeSource(
                        rs.getLong("tenant_id"),
                        String.valueOf(rs.getLong("id")),
                        "BILL",
                        "账单 " + rs.getString("period") + " 仍有 " + (rs.getLong("amount_cent") - rs.getLong("paid_cent"))
                                + " 分未付，请尽快处理",
                        "BILL_OVERDUE",
                        "URGENT",
                        "账单已逾期"),
                Timestamp.valueOf(now.minusDays(7)));
        return insertAll(rows, today);
    }

    private int scanFailedPayments(LocalDate today, LocalDateTime now) {
        List<NoticeSource> rows = jdbc.query(
                "SELECT tenant_id, out_trade_no FROM payment_order WHERE status = 'FAILED' AND created_at >= ?",
                (rs, i) -> new NoticeSource(
                        rs.getLong("tenant_id"),
                        rs.getString("out_trade_no"),
                        "ORDER",
                        "订单 " + rs.getString("out_trade_no") + " 支付失败，可重新发起支付",
                        "PAYMENT_FAILED",
                        "WARN",
                        "支付失败"),
                Timestamp.valueOf(now.minusDays(1)));
        return insertAll(rows, today);
    }

    private int insertAll(List<NoticeSource> rows, LocalDate today) {
        int created = 0;
        for (NoticeSource row : rows) {
            String dedup = row.type() + ":" + row.tenantId() + ":" + row.refId() + ":" + today;
            created += jdbc.update(
                    "INSERT INTO billing_notice (tenant_id, notice_type, level, title, content, ref_type, ref_id, "
                            + "dedup_key) VALUES (?, ?, ?, ?, ?, ?, ?, ?) "
                            + "ON DUPLICATE KEY UPDATE id = id",
                    row.tenantId(),
                    row.type(),
                    row.level(),
                    row.title(),
                    row.content(),
                    row.refType(),
                    row.refId(),
                    dedup);
        }
        return created;
    }

    private record NoticeSource(
            long tenantId, String refId, String refType, String content, String type, String level, String title) {}

    public record NoticeView(
            long id,
            String noticeType,
            String level,
            String title,
            String content,
            String refType,
            String refId,
            String status,
            java.time.Instant createdAt,
            java.time.Instant readAt) {}
}
