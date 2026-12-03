package com.faqplatform.statistic;

import org.springframework.jdbc.core.JdbcTemplate;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/**
 * 反馈待办：把「没答上」和「答了但不满意」的请求收敛成可处理的清单。
 */
public class FeedbackTodoQuery {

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
        }, tenantId, since, clamp(limit));
    }

    public List<NegativeItem> negative(Long tenantId, int days, int limit) {
        Timestamp since = since(days);
        return jdbcTemplate.query(SQL_NEGATIVE, (rs, rowNum) -> {
            Timestamp createdAt = rs.getTimestamp("created_at");
            long faqId = rs.getLong("faq_id");
            return new NegativeItem(rs.getString("trace_id"), rs.wasNull() ? null : faqId,
                    rs.getString("question"), rs.getString("remark"),
                    createdAt == null ? null : createdAt.toInstant());
        }, tenantId, since, clamp(limit));
    }

    private Timestamp since(int days) {
        return Timestamp.valueOf(LocalDate.now().minusDays(Math.min(Math.max(days, 1), 90) - 1L).atStartOfDay());
    }

    private int clamp(int limit) {
        return Math.min(Math.max(limit, 1), 200);
    }

    public record MissedItem(String question, long count, Instant lastAt) {
    }

    public record NegativeItem(String traceId, Long faqId, String question, String remark, Instant createdAt) {
    }
}
