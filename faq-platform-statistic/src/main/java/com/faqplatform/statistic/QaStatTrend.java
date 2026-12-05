package com.faqplatform.statistic;

import com.faqplatform.core.web.Limits;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 统计深化：按日趋势与 Top 榜。
 *
 * <p>与 {@link QaStatOverview} 同一套数据口径：历史日期优先读 {@code qa_stat_daily}，
 * 聚合未覆盖的日期回退明细，今天永远走明细（聚合最多滞后一个调度周期）。
 * 趋势图少一天或某天数字偏差，看的人就会怀疑整套统计，所以宁可多查一次明细。</p>
 */
public class QaStatTrend {

    private static final String SQL_DAILY_RANGE = "SELECT stat_date, total, faq_hits, fallbacks, "
            + "generated_count, rejected, cost_ms_sum, negative_feedback FROM qa_stat_daily "
            + "WHERE tenant_id = ? AND stat_date BETWEEN ? AND ?";

    private static final String SQL_DETAIL_BY_DAY = "SELECT DATE(created_at) AS d, COUNT(1) AS total, "
            + "COALESCE(SUM(CASE WHEN source = 'FAQ' THEN 1 ELSE 0 END), 0) AS faq_hits, "
            + "COALESCE(SUM(CASE WHEN source = 'FALLBACK' THEN 1 ELSE 0 END), 0) AS fallbacks, "
            + "COALESCE(SUM(CASE WHEN source = 'GENERATED' THEN 1 ELSE 0 END), 0) AS generated_count, "
            + "COALESCE(SUM(CASE WHEN source = 'REJECTED' THEN 1 ELSE 0 END), 0) AS rejected, "
            + "COALESCE(SUM(cost_ms), 0) AS cost_ms "
            + "FROM qa_call_log WHERE tenant_id = ? AND created_at >= ? AND created_at < ? "
            + "GROUP BY DATE(created_at)";

    private static final String SQL_NEGATIVE_BY_DAY = "SELECT DATE(created_at) AS d, COUNT(1) AS cnt "
            + "FROM faq_feedback WHERE tenant_id = ? AND created_at >= ? AND created_at < ? "
            + "AND useful = 0 GROUP BY DATE(created_at)";

    private static final String SQL_TOP_QUESTIONS = "SELECT question, COUNT(1) AS cnt FROM qa_call_log "
            + "WHERE tenant_id = ? AND created_at >= ? AND question IS NOT NULL AND question <> ''%s "
            + "GROUP BY question ORDER BY cnt DESC LIMIT ?";

    private static final String SQL_TOP_HITS = "SELECT l.hit_faq_id AS faq_id, MAX(f.question) AS question, "
            + "COUNT(1) AS cnt FROM qa_call_log l LEFT JOIN faq_item f ON f.id = l.hit_faq_id "
            + "WHERE l.tenant_id = ? AND l.created_at >= ? AND l.hit_faq_id IS NOT NULL "
            + "GROUP BY l.hit_faq_id ORDER BY cnt DESC LIMIT ?";

    private final JdbcTemplate jdbcTemplate;

    public QaStatTrend(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /** 按日趋势，最早一天在前。没有数据的日期也返回（全 0），保证横轴连续。 */
    public List<DailyPoint> trend(Long tenantId, int days) {
        int safeDays = Limits.days(days, Limits.MAX_WINDOW_DAYS);
        LocalDate today = LocalDate.now();
        LocalDate start = today.minusDays(safeDays - 1L);

        Map<LocalDate, DailyPoint> byDate = new HashMap<>(safeDays * 2);
        jdbcTemplate.query(
                SQL_DAILY_RANGE,
                rs -> {
                    LocalDate date = rs.getDate("stat_date").toLocalDate();
                    byDate.put(
                            date,
                            new DailyPoint(
                                    date,
                                    rs.getLong("total"),
                                    rs.getLong("faq_hits"),
                                    rs.getLong("fallbacks"),
                                    rs.getLong("generated_count"),
                                    rs.getLong("rejected"),
                                    rs.getLong("cost_ms_sum"),
                                    rs.getLong("negative_feedback")));
                },
                tenantId,
                Date.valueOf(start),
                Date.valueOf(today));

        // 历史日期里缺聚合行的，用明细一次补齐；今天无论有没有聚合行都覆盖为明细
        Map<LocalDate, DetailRow> detail =
                detailByDay(tenantId, start.atStartOfDay(), today.plusDays(1).atStartOfDay());
        Map<LocalDate, Long> negative =
                negativeByDay(tenantId, start.atStartOfDay(), today.plusDays(1).atStartOfDay());

        List<DailyPoint> points = new ArrayList<>(safeDays);
        for (LocalDate date = start; !date.isAfter(today); date = date.plusDays(1)) {
            DetailRow row = detail.get(date);
            if (date.equals(today) || (row != null && byDate.get(date) == null)) {
                DailyPoint d = row == null
                        ? new DailyPoint(date, 0, 0, 0, 0, 0, 0, negative.getOrDefault(date, 0L))
                        : new DailyPoint(
                                date,
                                row.total(),
                                row.faqHits(),
                                row.fallbacks(),
                                row.generated(),
                                row.rejected(),
                                row.costMs(),
                                negative.getOrDefault(date, 0L));
                points.add(d);
            } else if (byDate.containsKey(date)) {
                points.add(byDate.get(date));
            } else {
                points.add(new DailyPoint(date, 0, 0, 0, 0, 0, 0, negative.getOrDefault(date, 0L)));
            }
        }
        return points;
    }

    /**
     * Top 榜：高频问题与高命中 FAQ。
     *
     * @param source 只看某个命中来源（FAQ / FALLBACK / GENERATED / REJECTED），空表示全部
     */
    public TopReport top(Long tenantId, int days, int limit, String source) {
        int safeDays = Limits.days(days, Limits.MAX_WINDOW_DAYS);
        int safeLimit = Limits.size(limit);
        Timestamp from =
                Timestamp.valueOf(LocalDate.now().minusDays(safeDays - 1L).atStartOfDay());

        String sourceFilter = "";
        Object[] questionArgs;
        if (source != null && !source.isBlank()) {
            sourceFilter = " AND source = ?";
            questionArgs = new Object[] {tenantId, from, source.trim().toUpperCase(), safeLimit};
        } else {
            questionArgs = new Object[] {tenantId, from, safeLimit};
        }
        List<CountedQuestion> questions = jdbcTemplate.query(
                String.format(SQL_TOP_QUESTIONS, sourceFilter),
                (rs, rowNum) -> new CountedQuestion(rs.getString("question"), rs.getLong("cnt")),
                questionArgs);

        List<HitFaq> hits = jdbcTemplate.query(
                SQL_TOP_HITS,
                (rs, rowNum) -> {
                    long id = rs.getLong("faq_id");
                    return new HitFaq(id, rs.getString("question"), rs.getLong("cnt"));
                },
                tenantId,
                from,
                safeLimit);

        return new TopReport(safeDays, safeLimit, source, questions, hits);
    }

    private Map<LocalDate, DetailRow> detailByDay(
            Long tenantId, java.time.LocalDateTime from, java.time.LocalDateTime to) {
        Map<LocalDate, DetailRow> map = new HashMap<>();
        jdbcTemplate.query(
                SQL_DETAIL_BY_DAY,
                rs -> {
                    LocalDate date = rs.getDate("d").toLocalDate();
                    map.put(
                            date,
                            new DetailRow(
                                    rs.getLong("total"),
                                    rs.getLong("faq_hits"),
                                    rs.getLong("fallbacks"),
                                    rs.getLong("generated_count"),
                                    rs.getLong("rejected"),
                                    rs.getLong("cost_ms")));
                },
                tenantId,
                Timestamp.valueOf(from),
                Timestamp.valueOf(to));
        return map;
    }

    private Map<LocalDate, Long> negativeByDay(
            Long tenantId, java.time.LocalDateTime from, java.time.LocalDateTime to) {
        Map<LocalDate, Long> map = new HashMap<>();
        jdbcTemplate.query(
                SQL_NEGATIVE_BY_DAY,
                rs -> {
                    map.put(rs.getDate("d").toLocalDate(), rs.getLong("cnt"));
                },
                tenantId,
                Timestamp.valueOf(from),
                Timestamp.valueOf(to));
        return map;
    }

    private record DetailRow(long total, long faqHits, long fallbacks, long generated, long rejected, long costMs) {}

    /**
     * 单日数据点。
     *
     * @param date     日期
     * @param total    请求数
     * @param faqHits  FAQ 命中数
     * @param hitRate  命中率（FAQ 命中 / 有效请求，剔除被拒绝），无请求时为 0
     * @param avgCostMs 平均耗时
     */
    public record DailyPoint(
            LocalDate date,
            long total,
            long faqHits,
            long fallbacks,
            long generated,
            long rejected,
            long costMs,
            long negative) {

        public double hitRate() {
            long effective = Math.max(total - rejected, 0);
            if (effective == 0) {
                return 0D;
            }
            return Math.round(faqHits * 10000D / effective) / 10000D;
        }

        public double avgCostMs() {
            if (total <= 0) {
                return 0D;
            }
            return Math.round(costMs * 10000D / total) / 10000D;
        }
    }

    /** 高频问题。 */
    public record CountedQuestion(String question, long count) {}

    /**
     * 高命中 FAQ。
     *
     * @param faqId    FAQ 主键
     * @param question 快照里取到的问题文本；FAQ 已被物理删除时为 null
     */
    public record HitFaq(Long faqId, String question, long count) {}

    /**
     * @param days      实际生效窗口
     * @param limit     实际生效条数
     * @param source    生效的来源过滤，null 表示全部
     * @param questions 高频问题
     * @param topFaqs   高命中 FAQ
     */
    public record TopReport(
            int days, int limit, String source, List<CountedQuestion> questions, List<HitFaq> topFaqs) {}
}
