package com.faqplatform.statistic;

import com.faqplatform.core.web.Limits;
import org.springframework.jdbc.core.JdbcTemplate;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/**
 * 反馈待办：把「没答上」和「答了但不满意」的请求收敛成可处理的清单。
 */
public class FeedbackTodoQuery {

    /**
     * 未命中问题聚合。
     *
     * <p>依赖 V12 的 idx_call_fallback(tenant_id, source, created_at)。没有该索引时 source 过滤只能
     * 靠回表，优化器会退化成全表扫描：20 万行实测 71.4ms；有索引后走范围扫描只读单租户的
     * FALLBACK 行（实测 2031 行、8.3ms）。
     *
     * <p>GROUP BY question 仍会产生临时表，但输入已从全表降到单租户的未命中行，代价可以忽略。
     */
    private static final String SQL_MISSED = "SELECT question, COUNT(1) AS cnt, MAX(created_at) AS last_at "
            + "FROM qa_call_log WHERE tenant_id = ? AND created_at >= ? AND source = 'FALLBACK' "
            + "AND question IS NOT NULL GROUP BY question ORDER BY cnt DESC LIMIT ?";

    private static final String SQL_NEGATIVE = "SELECT f.trace_id, f.faq_id, f.remark, f.created_at, l.question "
            + "FROM faq_feedback f LEFT JOIN qa_call_log l "
            + "ON l.trace_id = f.trace_id AND l.tenant_id = f.tenant_id "
            + "WHERE f.tenant_id = ? AND f.created_at >= ? AND f.useful = 0 "
            + "ORDER BY f.id DESC LIMIT ?";

    private final JdbcTemplate jdbcTemplate;

    public FeedbackTodoQuery(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public List<MissedItem> missed(Long tenantId, int days, int limit) {
        Timestamp since = since(days);
        return jdbcTemplate.query(SQL_MISSED, (rs, rowNum) -> {
            Timestamp lastAt = rs.getTimestamp("last_at");
            return new MissedItem(rs.getString("question"), rs.getLong("cnt"),
                    lastAt == null ? null : lastAt.toInstant());
        }, tenantId, since, Limits.limit(limit));
    }

    public List<NegativeItem> negative(Long tenantId, int days, int limit) {
        Timestamp since = since(days);
        return jdbcTemplate.query(SQL_NEGATIVE, (rs, rowNum) -> {
            Timestamp createdAt = rs.getTimestamp("created_at");
            long faqId = rs.getLong("faq_id");
            return new NegativeItem(rs.getString("trace_id"), rs.wasNull() ? null : faqId,
                    rs.getString("question"), rs.getString("remark"),
                    createdAt == null ? null : createdAt.toInstant());
        }, tenantId, since, Limits.limit(limit));
    }

    private Timestamp since(int days) {
        return Timestamp.valueOf(LocalDate.now().minusDays(Limits.days(days, Limits.MAX_WINDOW_DAYS) - 1L).atStartOfDay());
    }

    /** 同一条未命中问题的聚合：次数与最近出现时间。 */
    public record MissedItem(String question, long count, Instant lastAt) {
    }

    /** 一条负反馈明细，关联原始请求 trace。 */
    public record NegativeItem(String traceId, Long faqId, String question, String remark, Instant createdAt) {
    }
}
