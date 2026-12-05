package com.faqplatform.statistic;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ScriptUtils;

/**
 * 趋势与 Top 榜：日期连续性、聚合优先 / 缺聚合回退明细、今天走明细、命中率与 Top 排序。
 */
class QaStatTrendTest {

    private JdbcTemplate jdbcTemplate;
    private QaStatTrend trend;

    private final LocalDate today = LocalDate.now();
    private final LocalDate yesterday = today.minusDays(1);
    private final LocalDate twoDaysAgo = today.minusDays(2);

    @BeforeEach
    void setUp() throws Exception {
        DriverManagerDataSource dataSource = new DriverManagerDataSource(
                "jdbc:h2:mem:stat-trend-" + System.nanoTime() + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
        this.jdbcTemplate = new JdbcTemplate(dataSource);
        try (Connection connection = dataSource.getConnection()) {
            ScriptUtils.executeSqlScript(connection, new ClassPathResource("schema-h2.sql"));
        }
        this.trend = new QaStatTrend(jdbcTemplate);
    }

    @Test
    void trendIsContinuousAndEndsToday() {
        log(1L, "FAQ", "如何申请账号", 10, yesterday.atTime(9, 0), 100L);

        List<QaStatTrend.DailyPoint> points = trend.trend(1L, 7);

        assertEquals(7, points.size());
        assertEquals(today.minusDays(6), points.get(0).date(), "横轴从窗口第一天开始");
        assertEquals(today, points.get(6).date(), "最后一天必须是今天");
        assertEquals(1L, points.get(5).total(), "昨天有 1 条明细，未聚合时回退明细");
        assertEquals(0L, points.get(0).total(), "没有数据的日期也要占位，值为 0");
    }

    @Test
    void aggregatedRowWinsOverDetail() {
        log(1L, "FAQ", "如何申请账号", 10, yesterday.atTime(9, 0), 100L);
        jdbcTemplate.update(
                "INSERT INTO qa_stat_daily (tenant_id, stat_date, total, faq_hits) VALUES (?, ?, ?, ?)",
                1L,
                java.sql.Date.valueOf(yesterday),
                99L,
                98L);

        QaStatTrend.DailyPoint point = trend.trend(1L, 2).get(0);

        assertEquals(99L, point.total(), "已聚合的日期以聚合行为准，不重复扫明细");
        assertEquals(98L, point.faqHits());
    }

    @Test
    void todayAlwaysReadsDetailEvenIfAggregated() {
        jdbcTemplate.update(
                "INSERT INTO qa_stat_daily (tenant_id, stat_date, total, faq_hits) VALUES (?, ?, ?, ?)",
                1L,
                java.sql.Date.valueOf(today),
                5L,
                5L);
        log(1L, "FAQ", "今天的问题", 20, today.atTime(8, 0), 10L);
        log(1L, "FALLBACK", "今天没命中", 30, today.atTime(9, 0), 20L);

        QaStatTrend.DailyPoint point = trend.trend(1L, 1).get(0);

        assertEquals(2L, point.total(), "今天的聚合行最多滞后一个调度周期，必须用明细");
        assertEquals(1L, point.faqHits());
    }

    @Test
    void hitRateExcludesRejectedRequests() {
        log(1L, "FAQ", "命中一", 10, yesterday.atTime(1, 0), 0L);
        log(1L, "FAQ", "命中二", 10, yesterday.atTime(2, 0), 0L);
        log(1L, "FAQ", "命中三", 10, yesterday.atTime(3, 0), 0L);
        log(1L, "REJECTED", "被拦一", 0, yesterday.atTime(4, 0), 0L);

        QaStatTrend.DailyPoint point = trend.trend(1L, 2).get(0);

        assertEquals(4L, point.total());
        assertEquals(1.0D, point.hitRate(), "剔除被拒绝请求后命中率应为 100%");
        assertEquals(7.5D, point.avgCostMs(), "耗时均值 = 合计 30 / 全部 4 条");
    }

    @Test
    void negativeFeedbackCountedPerDay() {
        jdbcTemplate.update(
                "INSERT INTO faq_feedback (tenant_id, trace_id, useful, created_at) VALUES (?, ?, ?, ?)",
                1L,
                "t1",
                0,
                Timestamp.valueOf(today.atTime(10, 0)));
        jdbcTemplate.update(
                "INSERT INTO faq_feedback (tenant_id, trace_id, useful, created_at) VALUES (?, ?, ?, ?)",
                2L,
                "t2",
                0,
                Timestamp.valueOf(today.atTime(10, 0)));

        assertEquals(1L, trend.trend(1L, 1).get(0).negative(), "负反馈按租户隔离");
        assertEquals(0L, trend.trend(3L, 1).get(0).negative());
    }

    @Test
    void topRanksQuestionsAndFiltersBySource() {
        log(1L, "FAQ", "如何申请账号", 10, today.atTime(1, 0), 0L);
        log(1L, "FAQ", "如何申请账号", 10, today.atTime(2, 0), 0L);
        log(1L, "FALLBACK", "找不到的问题", 0, today.atTime(3, 0), 0L);
        log(1L, "FAQ", "如何重置密码", 10, today.atTime(4, 0), 0L);

        QaStatTrend.TopReport all = trend.top(1L, 7, 10, null);
        assertEquals("如何申请账号", all.questions().get(0).question());
        assertEquals(2L, all.questions().get(0).count());

        QaStatTrend.TopReport fallbackOnly = trend.top(1L, 7, 10, "fallback");
        assertEquals(1, fallbackOnly.questions().size());
        assertEquals("找不到的问题", fallbackOnly.questions().get(0).question());
    }

    @Test
    void topFaqsJoinQuestionText() {
        jdbcTemplate.update(
                "INSERT INTO faq_item (id, tenant_id, question, question_hash, answer) VALUES (?, ?, ?, ?, ?)",
                7L,
                1L,
                "报销流程是什么样",
                "hash7",
                "答案");
        log(1L, "FAQ", "报销流程是什么样", 10, today.atTime(1, 0), 7L);
        log(1L, "FAQ", "报销流程是什么样", 10, today.atTime(2, 0), 7L);

        List<QaStatTrend.HitFaq> hits = trend.top(1L, 7, 10, "FAQ").topFaqs();

        assertEquals(1, hits.size());
        assertEquals(7L, hits.get(0).faqId());
        assertEquals("报销流程是什么样", hits.get(0).question());
        assertEquals(2L, hits.get(0).count());
    }

    @Test
    void windowIsClampedToLimit() {
        assertTrue(trend.trend(1L, 10_000).size() <= 90, "超过 90 天的窗口应被收敛");
    }

    private void log(
            Long tenantId, String source, String question, int costMs, java.time.LocalDateTime at, Long hitFaqId) {
        jdbcTemplate.update(
                "INSERT INTO qa_call_log (tenant_id, trace_id, question, source, cost_ms, hit_faq_id, "
                        + "created_at) VALUES (?, ?, ?, ?, ?, ?, ?)",
                tenantId,
                "trace-" + System.nanoTime(),
                question,
                source,
                costMs,
                hitFaqId,
                Timestamp.valueOf(at));
    }
}
