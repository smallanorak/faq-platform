package com.faqplatform.statistic;

import org.springframework.jdbc.core.JdbcTemplate;

import java.sql.Date;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;

/**
 * 问答概览统计。
 * <p>数据来源分两段：历史日期优先读 {@code qa_stat_daily} 聚合（由 {@link QaStatAggregationJob} 维护），
 * 当天读明细；聚合尚未覆盖完整的历史区间自动回退明细，
 * 保证「数字正确」优先于「查询快」。</p>
 */
public class QaStatOverview {

    private static final String SQL_SUMMARY = "SELECT COUNT(1) AS total, "
            + "COALESCE(SUM(CASE WHEN source = 'FAQ' THEN 1 ELSE 0 END), 0) AS faq_hits, "
            + "COALESCE(SUM(CASE WHEN source = 'FALLBACK' THEN 1 ELSE 0 END), 0) AS fallbacks, "
            + "COALESCE(SUM(CASE WHEN source = 'GENERATED' THEN 1 ELSE 0 END), 0) AS generated_count, "
            + "COALESCE(SUM(CASE WHEN source = 'REJECTED' THEN 1 ELSE 0 END), 0) AS rejected, "
            + "COALESCE(SUM(cost_ms), 0) AS cost_sum "
            + "FROM qa_call_log WHERE tenant_id = ? AND created_at >= ? AND created_at < ?";

    private static final String SQL_DAILY_COVERED = "SELECT COUNT(1) FROM qa_stat_daily "
            + "WHERE tenant_id = ? AND stat_date BETWEEN ? AND ?";

    private static final String SQL_DAILY_SUM = "SELECT "
            + "COALESCE(SUM(total), 0) AS total, "
            + "COALESCE(SUM(faq_hits), 0) AS faq_hits, "
            + "COALESCE(SUM(fallbacks), 0) AS fallbacks, "
            + "COALESCE(SUM(generated_count), 0) AS generated_count, "
            + "COALESCE(SUM(rejected), 0) AS rejected, "
            + "COALESCE(SUM(cost_ms_sum), 0) AS cost_sum "
            + "FROM qa_stat_daily WHERE tenant_id = ? AND stat_date BETWEEN ? AND ?";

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
        LocalDate today = LocalDate.now();
        LocalDate start = today.minusDays(safeDays - 1L);
        LocalDate yesterday = today.minusDays(1);
        Timestamp windowStart = Timestamp.valueOf(start.atStartOfDay());

        Totals totals = new Totals();
        if (!start.isAfter(yesterday)) {
            long coveredDays = covered(tenantId, start, yesterday);
            long expectedDays = ChronoUnit.DAYS.between(start, yesterday) + 1;
            totals = coveredDays >= expectedDays
                    ? fromDaily(tenantId, start, yesterday)
                    : fromDetail(tenantId, start.atStartOfDay(), today.atStartOfDay());
        }
        // 今天永远走明细：聚合最多滞后一个调度周期
        totals = totals.plus(fromDetail(tenantId, today.atStartOfDay(), today.plusDays(1).atStartOfDay()));

        List<MissedQuestion> missed = jdbcTemplate.query(SQL_MISSED,
                (rs, rowNum) -> new MissedQuestion(rs.getString("question"), rs.getLong("cnt")),
                tenantId, windowStart, 10);

        Long negative = jdbcTemplate.queryForObject(SQL_NEGATIVE, Long.class, tenantId, windowStart);

        long effective = Math.max(totals.total - totals.rejected, 0);
        double hitRate = effective == 0 ? 0D : round(totals.faqHits * 1D / effective);
        Summary summary = new Summary(totals.total, totals.faqHits, totals.fallbacks,
                totals.generated, totals.rejected, totals.avgCost());
        return new Overview(safeDays, summary, hitRate, missed, negative == null ? 0 : negative);
    }

    private long covered(Long tenantId, LocalDate start, LocalDate end) {
        Long covered = jdbcTemplate.queryForObject(SQL_DAILY_COVERED, Long.class,
                tenantId, Date.valueOf(start), Date.valueOf(end));
        return covered == null ? 0 : covered;
    }

    private Totals fromDaily(Long tenantId, LocalDate start, LocalDate end) {
        return jdbcTemplate.query(SQL_DAILY_SUM, rs -> {
            Totals totals = new Totals();
            if (!rs.next()) {
                return totals;
            }
            totals.total = rs.getLong("total");
            totals.faqHits = rs.getLong("faq_hits");
            totals.fallbacks = rs.getLong("fallbacks");
            totals.generated = rs.getLong("generated_count");
            totals.rejected = rs.getLong("rejected");
            totals.costSum = rs.getLong("cost_sum");
            return totals;
        }, tenantId, Date.valueOf(start), Date.valueOf(end));
    }

    private Totals fromDetail(Long tenantId, LocalDateTime from, LocalDateTime to) {
        return jdbcTemplate.query(SQL_SUMMARY, rs -> {
            Totals totals = new Totals();
            if (!rs.next()) {
                return totals;
            }
            totals.total = rs.getLong("total");
            totals.faqHits = rs.getLong("faq_hits");
            totals.fallbacks = rs.getLong("fallbacks");
            totals.generated = rs.getLong("generated_count");
            totals.rejected = rs.getLong("rejected");
            totals.costSum = rs.getLong("cost_sum");
            return totals;
        }, tenantId, Timestamp.valueOf(from), Timestamp.valueOf(to));
    }

    private double round(double value) {
        return Math.round(value * 10000D) / 10000D;
    }

    /**
     * 各来源计数与耗时合计；均值由 {@code costSum / total} 得出，与聚合表口径一致。
     */
    private static final class Totals {

        private long total;
        private long faqHits;
        private long fallbacks;
        private long generated;
        private long rejected;
        private long costSum;

        Totals plus(Totals other) {
            Totals merged = new Totals();
            merged.total = total + other.total;
            merged.faqHits = faqHits + other.faqHits;
            merged.fallbacks = fallbacks + other.fallbacks;
            merged.generated = generated + other.generated;
            merged.rejected = rejected + other.rejected;
            merged.costSum = costSum + other.costSum;
            return merged;
        }

        double avgCost() {
            if (total <= 0) {
                return 0D;
            }
            return Math.round(costSum * 10000D / total) / 10000D;
        }
    }

    public record Summary(long total, long faqHits, long fallbacks, long generated, long rejected, double avgCostMs) {
    }

    public record MissedQuestion(String question, long count) {
    }

    /**
     * @param days          统计窗口天数
     * @param summary       总量明细
     * @param hitRate       命中率（FAQ 命中 / 有效请求，剔除被安全策略拒绝的请求）
     * @param topMissed     未命中最多的问题
     * @param negativeCount 负反馈数
     */
    public record Overview(int days, Summary summary, double hitRate,
                           List<MissedQuestion> topMissed, long negativeCount) {
    }
}
