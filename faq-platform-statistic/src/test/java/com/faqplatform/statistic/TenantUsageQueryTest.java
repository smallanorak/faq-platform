package com.faqplatform.statistic;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Date;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

class TenantUsageQueryTest {

    private JdbcTemplate jdbc;

    private TenantUsageQuery query;

    @BeforeEach
    void setUp() {
        DriverManagerDataSource ds = new DriverManagerDataSource(
                "jdbc:h2:mem:usage" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
        jdbc = new JdbcTemplate(ds);
        jdbc.execute("CREATE TABLE qa_call_log (id BIGINT AUTO_INCREMENT PRIMARY KEY, tenant_id BIGINT, "
                + "source VARCHAR(16), question VARCHAR(255), cost_ms INT, hit_faq_id BIGINT NULL, "
                + "created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP)");
        jdbc.execute(
                "CREATE TABLE qa_stat_daily (id BIGINT AUTO_INCREMENT PRIMARY KEY, tenant_id BIGINT, stat_date DATE, "
                        + "total BIGINT DEFAULT 0, faq_hits BIGINT DEFAULT 0, fallbacks BIGINT DEFAULT 0, generated_count BIGINT DEFAULT 0, "
                        + "rejected BIGINT DEFAULT 0, billable_calls BIGINT DEFAULT 0, prompt_tokens BIGINT DEFAULT 0, "
                        + "completion_tokens BIGINT DEFAULT 0, cost_ms_sum BIGINT DEFAULT 0, negative_feedback BIGINT DEFAULT 0)");
        jdbc.execute(
                "CREATE TABLE faq_feedback (id BIGINT AUTO_INCREMENT PRIMARY KEY, tenant_id BIGINT, useful BOOLEAN, "
                        + "created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP)");
        query = new TenantUsageQuery(jdbc, new QaStatTrend(jdbc));
    }

    @Test
    void overviewCombinesTodayDetailAndMonthAggregate() {
        call("FAQ", "怎么退款", 100);
        call("GENERATED", "营业时间", 300);
        call("REJECTED", "无关问题", 5);
        jdbc.update(
                "INSERT INTO qa_stat_daily (tenant_id, stat_date, total, billable_calls, prompt_tokens, completion_tokens) "
                        + "VALUES (1, ?, 8, 6, 1200, 300)",
                Date.valueOf(LocalDateTime.now().toLocalDate().withDayOfMonth(1)));

        TenantUsageQuery.Overview o = query.overview(1L);
        assertThat(o.todayTotal()).isEqualTo(3);
        assertThat(o.todayFaqHits()).isEqualTo(1);
        assertThat(o.todayRejected()).isEqualTo(1);
        assertThat(o.hitRate()).isEqualTo(0.5D);
        assertThat(o.avgCostMs()).isEqualTo(135D);
        assertThat(o.monthBillable()).isEqualTo(6);
        assertThat(o.tokens()).isEqualTo(1500);
    }

    @Test
    void overviewExposesYesterdayBaselineForCards() {
        callYesterday("FAQ", "昨天的问题", 200);
        callYesterday("FALLBACK", "昨天的兜底", 100);
        call("FAQ", "今天的问题", 100);

        TenantUsageQuery.Overview o = query.overview(1L);
        assertThat(o.todayTotal()).isEqualTo(1);
        assertThat(o.yesterdayTotal()).isEqualTo(2);
        assertThat(o.yesterdayHitRate()).isEqualTo(0.5D);
        assertThat(o.yesterdayAvgCostMs()).isEqualTo(150D);
        assertThat(o.lastMonthBillable()).isZero();
    }

    @Test
    void lastMonthBillableIsIsolatedByTenantAndMonth() {
        Date prevMonthDay =
                Date.valueOf(LocalDateTime.now().toLocalDate().withDayOfMonth(1).minusMonths(1));
        jdbc.update(
                "INSERT INTO qa_stat_daily (tenant_id, stat_date, total, billable_calls) VALUES (1, ?, 10, 7)",
                prevMonthDay);
        jdbc.update(
                "INSERT INTO qa_stat_daily (tenant_id, stat_date, total, billable_calls) VALUES (2, ?, 10, 9)",
                prevMonthDay);

        assertThat(query.overview(1L).lastMonthBillable()).isEqualTo(7);
    }

    @Test
    void topMissedOnlyCountsFallbackAndIsolatesTenant() {
        call("FALLBACK", "发票怎么开", 10);
        call("FALLBACK", "发票怎么开", 10);
        call("FALLBACK", "能开发票吗", 10);
        call("FAQ", "退款", 10);
        insertOtherTenantFallback();

        assertThat(query.topMissed(1L, 7, 10))
                .extracting(TenantUsageQuery.MissedQuestion::question)
                .containsExactly("发票怎么开", "能开发票吗");
    }

    @Test
    void trendReturnsContinuousDays() {
        call("FAQ", "退款", 10);
        assertThat(query.trend(1L, 7))
                .hasSize(7)
                .last()
                .extracting(QaStatTrend.DailyPoint::total)
                .isEqualTo(1L);
    }

    private void call(String source, String question, int cost) {
        callAt(source, question, cost, LocalDateTime.now().minusMinutes(1));
    }

    private void callYesterday(String source, String question, int cost) {
        callAt(source, question, cost, LocalDate.now().minusDays(1).atTime(12, 0));
    }

    private void callAt(String source, String question, int cost, LocalDateTime createdAt) {
        jdbc.update(
                "INSERT INTO qa_call_log (tenant_id, source, question, cost_ms, created_at) VALUES (1, ?, ?, ?, ?)",
                source,
                question,
                cost,
                Timestamp.valueOf(createdAt));
    }

    private void insertOtherTenantFallback() {
        jdbc.update(
                "INSERT INTO qa_call_log (tenant_id, source, question, cost_ms, created_at) VALUES (2, 'FALLBACK', '别家问题', 5, ?)",
                Timestamp.valueOf(LocalDateTime.now().minusMinutes(1)));
    }
}
