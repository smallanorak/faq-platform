package com.faqplatform.statistic;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.sql.Connection;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ScriptUtils;

/**
 * 日聚合：写入口径、幂等性，以及概览在「已聚合」与「未聚合」两种数据状态下结果一致。
 */
class QaStatAggregatorTest {

    private JdbcTemplate jdbcTemplate;
    private QaStatAggregator aggregator;
    private QaStatOverview overview;

    private final LocalDate today = LocalDate.now();
    private final LocalDate yesterday = today.minusDays(1);

    @BeforeEach
    void setUp() throws Exception {
        DriverManagerDataSource dataSource = new DriverManagerDataSource(
                "jdbc:h2:mem:stat-" + System.nanoTime() + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
        this.jdbcTemplate = new JdbcTemplate(dataSource);
        try (Connection connection = dataSource.getConnection()) {
            ScriptUtils.executeSqlScript(connection, new ClassPathResource("schema-h2.sql"));
        }
        this.aggregator = new QaStatAggregator(jdbcTemplate);
        this.overview = new QaStatOverview(jdbcTemplate);
    }

    @Test
    void aggregatesBillableCallsAndTokens() {
        log(1L, "FAQ", 10, "命中问题", yesterday.atTime(9, 0), 120, 30);
        log(1L, "GENERATED", 20, "生成问题", yesterday.atTime(10, 0), 200, 80);
        log(1L, "REJECTED", 0, "敏感问题", yesterday.atTime(11, 0), 50, 0);

        aggregator.aggregate(yesterday);

        assertEquals(2L, countOf(1L, "billable_calls"), "REJECTED 不计入计费调用");
        assertEquals(370L, countOf(1L, "prompt_tokens"));
        assertEquals(110L, countOf(1L, "completion_tokens"));
    }

    @Test
    void aggregatesCallLogAndFeedbackByTenantAndDate() {
        log(1L, "FAQ", 10, "如何申请账号", yesterday.atTime(9, 0));
        log(1L, "FAQ", 20, "如何重置密码", yesterday.atTime(10, 0));
        log(1L, "FALLBACK", 30, "食堂几点开门", yesterday.atTime(11, 0));
        log(2L, "FAQ", 5, "另一租户", yesterday.atTime(12, 0));

        jdbcTemplate.update(
                "INSERT INTO faq_feedback (tenant_id, trace_id, faq_id, useful, remark, created_at) "
                        + "VALUES (1, 't-1', 1, 0, '没用', ?)",
                Timestamp.valueOf(yesterday.atTime(13, 0)));

        int tenants = aggregator.aggregate(yesterday);

        assertEquals(2, tenants, "两个租户各写一行");
        assertEquals(3L, countOf(1L, "total"));
        assertEquals(2L, countOf(1L, "faq_hits"));
        assertEquals(1L, countOf(1L, "fallbacks"));
        assertEquals(60L, countOf(1L, "cost_ms_sum"));
        assertEquals(1L, countOf(1L, "negative_feedback"));
        assertEquals(1L, countOf(2L, "total"), "跨租户必须分开统计");
    }

    @Test
    void aggregateIsIdempotent() {
        log(1L, "FAQ", 10, "问题", yesterday.atTime(9, 0));

        aggregator.aggregate(yesterday);
        aggregator.aggregate(yesterday);
        aggregator.aggregate(yesterday);

        assertEquals(
                1,
                jdbcTemplate.queryForObject("SELECT COUNT(1) FROM qa_stat_daily WHERE tenant_id = 1", Integer.class));
        assertEquals(1L, countOf(1L, "total"), "重复聚合不得累加");
    }

    @Test
    void overviewMatchesDetailWhetherAggregatedOrNot() {
        log(1L, "FAQ", 10, "问题A", yesterday.atTime(9, 0));
        log(1L, "FALLBACK", 20, "问题B", yesterday.atTime(10, 0));
        log(1L, "REJECTED", 0, "敏感问题", yesterday.atTime(11, 0));
        log(1L, "FAQ", 30, "问题C", today.atTime(1, 0));

        QaStatOverview.Overview before = overview.overview(1L, 2);
        aggregator.aggregate(yesterday);
        QaStatOverview.Overview after = overview.overview(1L, 2);

        assertEquals(4, before.summary().total());
        assertEquals(after.summary().total(), before.summary().total(), "聚合前后总数必须一致");
        assertEquals(after.summary().faqHits(), before.summary().faqHits());
        assertEquals(after.summary().rejected(), before.summary().rejected());
        assertEquals(after.hitRate(), before.hitRate(), "命中率分子分母都来自同一口径，聚合不应改变结果");
    }

    @Test
    void overviewFallsBackToDetailWhenDailyNotCovered() {
        // 只聚合昨天，但查询窗口是 3 天：前两天没有聚合行，必须回退明细而不是少算
        log(1L, "FAQ", 10, "前天问题", today.minusDays(2).atTime(9, 0));
        log(1L, "FAQ", 10, "昨天问题", yesterday.atTime(9, 0));

        aggregator.aggregate(yesterday);

        QaStatOverview.Overview result = overview.overview(1L, 3);
        assertEquals(2, result.summary().total(), "未覆盖的日期要回退明细，不能漏统计");
    }

    @Test
    void dailyIsUsedWhenEveryActiveDayCovered() {
        // 4 天窗口里只有 2 天有问答（中间那天既无日志也无聚合行），这两天都聚合后应直接读聚合表。
        // 断言方式：删掉明细，若概览仍能给出 2，说明走的是 qa_stat_daily 而不是明细。
        log(1L, "FAQ", 10, "三天前问题", today.minusDays(3).atTime(9, 0));
        log(1L, "FALLBACK", 20, "昨天问题", yesterday.atTime(9, 0));
        aggregator.aggregate(today.minusDays(3));
        aggregator.aggregate(yesterday);

        jdbcTemplate.update("DELETE FROM qa_call_log");

        QaStatOverview.Overview result = overview.overview(1L, 4);
        assertEquals(2, result.summary().total(), "空日期不应再阻塞聚合，这是低频租户的主要场景");
        assertEquals(1, result.summary().faqHits());
        assertEquals(1, result.summary().fallbacks());
    }

    @Test
    void detailStillUsedWhenActiveDayAggregationMissing() {
        // 同一天有明细但没聚合过 → 必须回退明细，否则会少算
        log(1L, "FAQ", 10, "三天前问题", today.minusDays(3).atTime(9, 0));
        aggregator.aggregate(yesterday);

        QaStatOverview.Overview result = overview.overview(1L, 4);
        assertEquals(1, result.summary().total(), "有明细但无聚合行的日期必须回退明细");
    }

    @Test
    void aggregateSingleTenantLeavesOtherTenantsUntouched() {
        log(1L, "FAQ", 10, "问题A", yesterday.atTime(9, 0));
        log(2L, "FAQ", 20, "问题B", yesterday.atTime(10, 0));

        int written = aggregator.aggregate(1L, yesterday);

        assertEquals(1, written);
        assertEquals(1L, countOf(1L, "total"));
        assertEquals(0, rowCount(2L), "单租户补算不得写入其他租户");
    }

    @Test
    void aggregateSingleTenantRecomputesExistingRow() {
        log(1L, "FAQ", 10, "问题A", yesterday.atTime(9, 0));
        aggregator.aggregate(yesterday);
        // 聚合跑完之后才落库的历史数据（补录、异步落库延迟）
        log(1L, "FALLBACK", 20, "问题B", yesterday.atTime(10, 0));

        aggregator.aggregate(1L, yesterday);

        assertEquals(2L, countOf(1L, "total"), "补算要把晚到的数据算进去");
        assertEquals(1L, countOf(1L, "fallbacks"));
    }

    private int rowCount(long tenantId) {
        Integer rows = jdbcTemplate.queryForObject(
                "SELECT COUNT(1) FROM qa_stat_daily WHERE tenant_id = ?", Integer.class, tenantId);
        return rows == null ? 0 : rows;
    }

    private void log(long tenantId, String source, int costMs, String question, LocalDateTime at) {
        log(tenantId, source, costMs, question, at, null, null);
    }

    private void log(
            long tenantId,
            String source,
            int costMs,
            String question,
            LocalDateTime at,
            Integer promptTokens,
            Integer completionTokens) {
        jdbcTemplate.update(
                "INSERT INTO qa_call_log "
                        + "(tenant_id, app_id, trace_id, question, source, top_score, cost_ms, "
                        + "prompt_tokens, completion_tokens, created_at) "
                        + "VALUES (?, 'demo-app', ?, ?, ?, 0, ?, ?, ?, ?)",
                tenantId,
                "trace-" + System.nanoTime(),
                question,
                source,
                costMs,
                promptTokens,
                completionTokens,
                Timestamp.valueOf(at));
    }

    private long countOf(long tenantId, String column) {
        Long value = jdbcTemplate.queryForObject(
                "SELECT " + column + " FROM qa_stat_daily WHERE tenant_id = ?", Long.class, tenantId);
        return value == null ? -1 : value;
    }
}
