package com.faqplatform.statistic;

import java.sql.Timestamp;
import java.time.LocalDate;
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

    /** 昨日整天，用于概览卡片的环比基数 */
    private static final String SQL_DAY_RANGE = "SELECT COUNT(1) AS total, "
            + "COALESCE(SUM(CASE WHEN source = 'FAQ' THEN 1 ELSE 0 END), 0) AS faq_hits, "
            + "COALESCE(SUM(CASE WHEN source = 'GENERATED' THEN 1 ELSE 0 END), 0) AS generated_count, "
            + "COALESCE(SUM(CASE WHEN source = 'FALLBACK' THEN 1 ELSE 0 END), 0) AS fallbacks, "
            + "COALESCE(SUM(CASE WHEN source = 'REJECTED' THEN 1 ELSE 0 END), 0) AS rejected, "
            + "COALESCE(SUM(cost_ms), 0) AS cost_ms FROM qa_call_log "
            + "WHERE tenant_id = ? AND created_at >= ? AND created_at < ?";

    private static final String SQL_MONTH = "SELECT COALESCE(SUM(total), 0) AS total, "
            + "COALESCE(SUM(billable_calls), 0) AS billable, "
            + "COALESCE(SUM(prompt_tokens), 0) AS prompt_tokens, "
            + "COALESCE(SUM(completion_tokens), 0) AS completion_tokens FROM qa_stat_daily "
            + "WHERE tenant_id = ? AND stat_date >= ? AND stat_date < ?";

    private static final String SQL_MONTH_RANGE_BILLABLE = "SELECT COALESCE(SUM(billable_calls), 0) AS billable "
            + "FROM qa_stat_daily WHERE tenant_id = ? AND stat_date >= ? AND stat_date < ?";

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
        LocalDate todayDate = LocalDate.now();
        Timestamp todayStart = Timestamp.valueOf(todayDate.atStartOfDay());
        Timestamp yesterdayStart = Timestamp.valueOf(todayDate.minusDays(1).atStartOfDay());
        LocalDate monthStart = todayDate.withDayOfMonth(1);
        LocalDate nextMonthStart = monthStart.plusMonths(1);
        LocalDate prevMonthStart = monthStart.minusMonths(1);

        TodayRow t = queryDay(tenantId, SQL_TODAY, todayStart);
        TodayRow y = queryDay(tenantId, SQL_DAY_RANGE, yesterdayStart, todayStart);

        List<MonthRow> month = jdbc.query(
                SQL_MONTH,
                (rs, rowNum) -> new MonthRow(
                        rs.getLong("total"),
                        rs.getLong("billable"),
                        rs.getLong("prompt_tokens"),
                        rs.getLong("completion_tokens")),
                tenantId,
                java.sql.Date.valueOf(monthStart),
                java.sql.Date.valueOf(nextMonthStart));

        MonthRow m = month.isEmpty() ? new MonthRow(0, 0, 0, 0) : month.get(0);
        Long prevMonthBillable = jdbc.queryForObject(
                SQL_MONTH_RANGE_BILLABLE,
                Long.class,
                tenantId,
                java.sql.Date.valueOf(prevMonthStart),
                java.sql.Date.valueOf(monthStart));

        return new Overview(
                t.total(),
                t.faqHits(),
                t.generated(),
                t.fallbacks(),
                t.rejected(),
                hitRate(t),
                avgCostMs(t),
                m.total(),
                m.billable(),
                m.promptTokens(),
                m.completionTokens(),
                y.total(),
                hitRate(y),
                avgCostMs(y),
                prevMonthBillable == null ? 0L : prevMonthBillable);
    }

    private TodayRow queryDay(Long tenantId, String sql, Timestamp... range) {
        List<TodayRow> rows = jdbc.query(
                sql,
                (rs, rowNum) -> new TodayRow(
                        rs.getLong("total"),
                        rs.getLong("faq_hits"),
                        rs.getLong("generated_count"),
                        rs.getLong("fallbacks"),
                        rs.getLong("rejected"),
                        rs.getLong("cost_ms")),
                prepend(tenantId, range));
        return rows.isEmpty() ? new TodayRow(0, 0, 0, 0, 0, 0) : rows.get(0);
    }

    private static Object[] prepend(Long tenantId, Object[] rest) {
        Object[] args = new Object[rest.length + 1];
        args[0] = tenantId;
        System.arraycopy(rest, 0, args, 1, rest.length);
        return args;
    }

    /** 命中率分母是有效请求（总数减被拒绝），没有有效请求时按 0 处理 */
    private static double hitRate(TodayRow row) {
        long effective = Math.max(row.total() - row.rejected(), 0);
        return effective == 0 ? 0D : Math.round(row.faqHits() * 10000D / effective) / 10000D;
    }

    private static double avgCostMs(TodayRow row) {
        return row.total() == 0 ? 0D : Math.round(row.costMs() * 10000D / row.total()) / 10000D;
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
     * @param yesterdayTotal 昨日请求总数，概览卡片算环比用
     * @param yesterdayHitRate 昨日命中率
     * @param yesterdayAvgCostMs 昨日平均耗时
     * @param lastMonthBillable 上月整月计费调用数，作为「本月计费调用」卡片的对比基数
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
            long completionTokens,
            long yesterdayTotal,
            double yesterdayHitRate,
            double yesterdayAvgCostMs,
            long lastMonthBillable) {

        public long tokens() {
            return promptTokens + completionTokens;
        }
    }

    public record MissedQuestion(String question, long count) {}
}
