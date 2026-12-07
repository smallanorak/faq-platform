package com.faqplatform.statistic;

import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 门户用量看板：今日实时指标走明细，月度计费口径走 {@code qa_stat_daily}。
 *
 * <p>与后台统计共用同一口径：REJECTED 不计入计费调用；命中率与平均耗时都以「有效请求」为分母，
 * 避免被拒绝请求把指标拉低。</p>
 */
public class TenantUsageQuery {

    private static final String SQL_TODAY = "SELECT COUNT(1) AS total, "
            + "COALESCE(SUM(CASE WHEN source = 'FAQ' THEN 1 ELSE 0 END), 0) AS faq_hits, "
            + "COALESCE(SUM(CASE WHEN source = 'GENERATED' THEN 1 ELSE 0 END), 0) AS generated_count, "
            + "COALESCE(SUM(CASE WHEN source = 'FALLBACK' THEN 1 ELSE 0 END), 0) AS fallbacks, "
            + "COALESCE(SUM(CASE WHEN source = 'REJECTED' THEN 1 ELSE 0 END), 0) AS rejected, "
            + "COALESCE(SUM(cost_ms), 0) AS cost_ms FROM qa_call_log "
            + "WHERE tenant_id = ? AND created_at >= ?";

    private static final String SQL_MONTH = "SELECT COALESCE(SUM(total), 0) AS total, "
            + "COALESCE(SUM(billable_calls), 0) AS billable, "
            + "COALESCE(SUM(prompt_tokens), 0) AS prompt_tokens, "
            + "COALESCE(SUM(completion_tokens), 0) AS completion_tokens FROM qa_stat_daily "
            + "WHERE tenant_id = ? AND stat_date >= ?";

    private static final String SQL_TOP_MISSED = "SELECT question, COUNT(1) AS cnt FROM qa_call_log "
            + "WHERE tenant_id = ? AND source = 'FALLBACK' AND created_at >= ? "
            + "AND question IS NOT NULL AND question <> '' GROUP BY question ORDER BY cnt DESC LIMIT ?";

    private final JdbcTemplate jdbc;

    private final QaStatTrend trend;

    public TenantUsageQuery(JdbcTemplate jdbc, QaStatTrend trend) {
        this.jdbc = jdbc;
        this.trend = trend;
    }

    public Overview overview(Long tenantId) {
        Timestamp todayStart =
                Timestamp.valueOf(LocalDateTime.now().toLocalDate().atStartOfDay());
        List<TodayRow> today = jdbc.query(
                SQL_TODAY,
                (rs, rowNum) -> new TodayRow(
                        rs.getLong("total"),
                        rs.getLong("faq_hits"),
                        rs.getLong("generated_count"),
                        rs.getLong("fallbacks"),
                        rs.getLong("rejected"),
                        rs.getLong("cost_ms")),
                tenantId,
                todayStart);

        List<MonthRow> month = jdbc.query(
                SQL_MONTH,
                (rs, rowNum) -> new MonthRow(
                        rs.getLong("total"),
                        rs.getLong("billable"),
                        rs.getLong("prompt_tokens"),
                        rs.getLong("completion_tokens")),
                tenantId,
                java.sql.Date.valueOf(LocalDate.now().withDayOfMonth(1)));

        TodayRow t = today.isEmpty() ? new TodayRow(0, 0, 0, 0, 0, 0) : today.get(0);
        MonthRow m = month.isEmpty() ? new MonthRow(0, 0, 0, 0) : month.get(0);
        long effective = Math.max(t.total() - t.rejected(), 0);
        double hitRate = effective == 0 ? 0D : Math.round(t.faqHits() * 10000D / effective) / 10000D;
        double avgCostMs = t.total() == 0 ? 0D : Math.round(t.costMs() * 10000D / t.total()) / 10000D;
        return new Overview(
                t.total(),
                t.faqHits(),
                t.generated(),
                t.fallbacks(),
                t.rejected(),
                hitRate,
                avgCostMs,
                m.total(),
                m.billable(),
                m.promptTokens(),
                m.completionTokens());
    }

    public List<QaStatTrend.DailyPoint> trend(Long tenantId, int days) {
        return trend.trend(tenantId, days);
    }

    public List<MissedQuestion> topMissed(Long tenantId, int days, int limit) {
        int safeDays = Math.min(Math.max(days, 1), 90);
        int safeLimit = Math.min(Math.max(limit, 1), 50);
        Timestamp from =
                Timestamp.valueOf(LocalDate.now().minusDays(safeDays - 1L).atStartOfDay());
        return jdbc.query(
                SQL_TOP_MISSED,
                (rs, rowNum) -> new MissedQuestion(rs.getString("question"), rs.getLong("cnt")),
                tenantId,
                from,
                safeLimit);
    }

    private record TodayRow(long total, long faqHits, long generated, long fallbacks, long rejected, long costMs) {}

    private record MonthRow(long total, long billable, long promptTokens, long completionTokens) {}

    /**
     * @param hitRate    FAQ 命中率（0-1，四位小数）
     * @param avgCostMs  平均耗时（毫秒，两位小数）
     * @param monthCalls 本月请求总数
     * @param monthBillable 本月计费调用数（排除 REJECTED）
     */
    public record Overview(
            long todayTotal,
            long todayFaqHits,
            long todayGenerated,
            long todayFallbacks,
            long todayRejected,
            double hitRate,
            double avgCostMs,
            long monthCalls,
            long monthBillable,
            long promptTokens,
            long completionTokens) {

        public long tokens() {
            return promptTokens + completionTokens;
        }
    }

    public record MissedQuestion(String question, long count) {}
}
