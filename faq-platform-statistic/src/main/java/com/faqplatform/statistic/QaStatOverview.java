package com.faqplatform.statistic;

import org.springframework.jdbc.core.JdbcTemplate;

import java.sql.Timestamp;
import java.time.LocalDate;
import java.util.List;

/**
 * 问答概览统计（Lite 直查明细，数据量上万后改为按日聚合表）。
 */
public class QaStatOverview {

    private static final String SQL_SUMMARY = "SELECT COUNT(1) AS total, "
            + "COALESCE(SUM(CASE WHEN source = 'FAQ' THEN 1 ELSE 0 END), 0) AS faq_hits, "
            + "COALESCE(SUM(CASE WHEN source = 'FALLBACK' THEN 1 ELSE 0 END), 0) AS fallbacks, "
            + "COALESCE(SUM(CASE WHEN source = 'GENERATED' THEN 1 ELSE 0 END), 0) AS generated_count, "
            + "COALESCE(SUM(CASE WHEN source = 'REJECTED' THEN 1 ELSE 0 END), 0) AS rejected, "
            + "COALESCE(AVG(cost_ms), 0) AS avg_cost "
            + "FROM qa_call_log WHERE tenant_id = ? AND created_at >= ?";

    private static final String SQL_MISSED = "SELECT question, COUNT(1) AS cnt FROM qa_call_log "
            + "WHERE tenant_id = ? AND created_at >= ? AND source = 'FALLBACK' AND question IS NOT NULL "
            + "GROUP BY question ORDER BY cnt DESC LIMIT ?";

    private static final String SQL_NEGATIVE = "SELECT COUNT(1) FROM faq_feedback "
            + "WHERE tenant_id = ? AND created_at >= ? AND useful = 0";

    private final JdbcTemplate jdbcTemplate;

    public QaStatOverview(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public Overview overview(Long tenantId, int days) {
        int safeDays = Math.min(Math.max(days, 1), 90);
        Timestamp since = Timestamp.valueOf(LocalDate.now().minusDays(safeDays - 1L).atStartOfDay());

        Summary summary = jdbcTemplate.query(SQL_SUMMARY, rs -> {
            if (!rs.next()) {
                return new Summary(0, 0, 0, 0, 0, 0D);
            }
            return new Summary(rs.getLong("total"), rs.getLong("faq_hits"), rs.getLong("fallbacks"),
                    rs.getLong("generated_count"), rs.getLong("rejected"), rs.getDouble("avg_cost"));
        }, tenantId, since);

        List<MissedQuestion> missed = jdbcTemplate.query(SQL_MISSED,
                (rs, rowNum) -> new MissedQuestion(rs.getString("question"), rs.getLong("cnt")),
                tenantId, since, 10);

        Long negative = jdbcTemplate.queryForObject(SQL_NEGATIVE, Long.class, tenantId, since);

        long effective = Math.max(summary.total() - summary.rejected(), 0);
        double hitRate = effective == 0 ? 0D : round(summary.faqHits() * 1D / effective);
        return new Overview(safeDays, summary, hitRate, missed, negative == null ? 0 : negative);
    }

    private double round(double value) {
        return Math.round(value * 10000D) / 10000D;
    }

    public record Summary(long total, long faqHits, long fallbacks, long generated, long rejected, double avgCostMs) {
    }

    public record MissedQuestion(String question, long count) {
    }

    /**
     * @param days         统计窗口天数
     * @param summary      总量明细
     * @param hitRate      命中率（FAQ 命中 / 有效请求，剔除被安全策略拒绝的请求）
     * @param topMissed    未命中最多的问题
     * @param negativeCount 负反馈数
     */
    public record Overview(int days, Summary summary, double hitRate,
                           List<MissedQuestion> topMissed, long negativeCount) {
    }
}
