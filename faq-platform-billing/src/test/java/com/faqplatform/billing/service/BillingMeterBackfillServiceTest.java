package com.faqplatform.billing.service;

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

class BillingMeterBackfillServiceTest {

    private JdbcTemplate jdbc;

    private BillingMeterBackfillService service;

    @BeforeEach
    void setUp() {
        DriverManagerDataSource ds = new DriverManagerDataSource(
                "jdbc:h2:mem:backfill" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
        jdbc = new JdbcTemplate(ds);
        jdbc.execute("CREATE TABLE tenant (id BIGINT PRIMARY KEY, code VARCHAR(64), deleted TINYINT DEFAULT 0)");
        jdbc.execute(
                "CREATE TABLE qa_stat_daily (id BIGINT AUTO_INCREMENT PRIMARY KEY, tenant_id BIGINT, stat_date DATE, "
                        + "total BIGINT DEFAULT 0, faq_hits BIGINT DEFAULT 0, fallbacks BIGINT DEFAULT 0, generated_count BIGINT DEFAULT 0, "
                        + "rejected BIGINT DEFAULT 0, billable_calls BIGINT DEFAULT 0, prompt_tokens BIGINT DEFAULT 0, "
                        + "completion_tokens BIGINT DEFAULT 0, cost_ms_sum BIGINT DEFAULT 0, negative_feedback BIGINT DEFAULT 0)");
        jdbc.execute(
                "CREATE TABLE qa_call_log (id BIGINT AUTO_INCREMENT PRIMARY KEY, tenant_id BIGINT, app_id VARCHAR(64), "
                        + "trace_id VARCHAR(64), question VARCHAR(255), source VARCHAR(32), top_score DOUBLE, hit_faq_id BIGINT, "
                        + "cost_ms BIGINT, prompt_tokens BIGINT, completion_tokens BIGINT, created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP)");
        jdbc.execute("CREATE TABLE billing_meter_event (id BIGINT AUTO_INCREMENT PRIMARY KEY, tenant_id BIGINT, "
                + "trace_id VARCHAR(64), calls BIGINT, model_tier VARCHAR(16) DEFAULT 'BASIC', "
                + "prompt_tokens BIGINT, completion_tokens BIGINT, "
                + "source VARCHAR(16), stat_date DATE, created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP, "
                + "UNIQUE (tenant_id, trace_id))");
        jdbc.execute("CREATE TABLE billing_meter_daily (id BIGINT AUTO_INCREMENT PRIMARY KEY, tenant_id BIGINT, "
                + "stat_date DATE, calls BIGINT, prompt_tokens BIGINT, completion_tokens BIGINT, "
                + "platform_tokens BIGINT DEFAULT 0, stable_tokens BIGINT DEFAULT 0, custom_tokens BIGINT DEFAULT 0, "
                + "amount_cent BIGINT, "
                + "created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP, updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP, "
                + "UNIQUE (tenant_id, stat_date))");
        jdbc.execute("CREATE TABLE billing_account (id BIGINT AUTO_INCREMENT PRIMARY KEY, tenant_id BIGINT UNIQUE, "
                + "credit_limit_cent BIGINT DEFAULT 0, spend_cap_cent BIGINT DEFAULT 0, reserved_cent BIGINT DEFAULT 0, "
                + "status VARCHAR(16), created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP, "
                + "updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP)");
        jdbc.execute("CREATE TABLE billing_reservation (id BIGINT AUTO_INCREMENT PRIMARY KEY, tenant_id BIGINT, "
                + "trace_id VARCHAR(64), reserved_cent BIGINT, status VARCHAR(16), expires_at TIMESTAMP, "
                + "created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP, updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP, "
                + "UNIQUE (tenant_id, trace_id))");
        jdbc.execute("CREATE TABLE billing_meter_backfill (id BIGINT AUTO_INCREMENT PRIMARY KEY, tenant_id BIGINT, "
                + "stat_date DATE, source VARCHAR(16), cutoff_at TIMESTAMP, checksum VARCHAR(64), "
                + "created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP, UNIQUE (tenant_id, stat_date, source))");
        jdbc.update("INSERT INTO tenant (id, code) VALUES (1, 'acme')");
        jdbc.update(
                "INSERT INTO qa_stat_daily (tenant_id, stat_date, billable_calls, prompt_tokens, completion_tokens) "
                        + "VALUES (1, ?, 10, 100, 50)",
                Date.valueOf("2026-11-14"));
        jdbc.update(
                "INSERT INTO qa_call_log (tenant_id, trace_id, source, prompt_tokens, completion_tokens, created_at) "
                        + "VALUES (1, 'before-1', 'FAQ', 10, 5, ?)",
                Timestamp.valueOf("2026-11-15 09:00:00"));
        jdbc.update(
                "INSERT INTO qa_call_log (tenant_id, trace_id, source, prompt_tokens, completion_tokens, created_at) "
                        + "VALUES (1, 'before-2', 'GENERATED', 10, 5, ?)",
                Timestamp.valueOf("2026-11-15 11:59:00"));
        jdbc.update(
                "INSERT INTO qa_call_log (tenant_id, trace_id, source, prompt_tokens, completion_tokens, created_at) "
                        + "VALUES (1, 'rejected', 'REJECTED', 999, 999, ?)",
                Timestamp.valueOf("2026-11-15 10:00:00"));
        jdbc.update(
                "INSERT INTO qa_call_log (tenant_id, trace_id, source, prompt_tokens, completion_tokens, created_at) "
                        + "VALUES (1, 'after-1', 'FAQ', 100, 50, ?)",
                Timestamp.valueOf("2026-11-15 13:00:00"));
        BillingMeterService meter = new BillingMeterService(jdbc, new BillingService(jdbc));
        service = new BillingMeterBackfillService(jdbc, meter, LocalDateTime.of(2026, 11, 15, 12, 0));
    }

    @Test
    void backfillsStatDaysAndCutoverDayDetailWithoutDoubleCounting() {
        BillingMeterBackfillService.BackfillSummary summary =
                service.rebuild(LocalDate.of(2026, 11, 14), LocalDate.of(2026, 11, 15), false);

        assertThat(summary.tenantDays()).isEqualTo(2);
        assertThat(summary.calls()).isEqualTo(12L);
        assertThat(summary.promptTokens()).isEqualTo(120L);
        assertThat(summary.completionTokens()).isEqualTo(60L);
        assertThat(jdbc.queryForObject(
                        "SELECT calls FROM billing_meter_daily WHERE stat_date = ?",
                        Long.class,
                        Date.valueOf("2026-11-14")))
                .isEqualTo(10L);
        assertThat(jdbc.queryForObject(
                        "SELECT calls FROM billing_meter_daily WHERE stat_date = ?",
                        Long.class,
                        Date.valueOf("2026-11-15")))
                .isEqualTo(2L);
    }

    @Test
    void repeatIsIdempotentAndCoverageIsClean() {
        service.rebuild(LocalDate.of(2026, 11, 14), LocalDate.of(2026, 11, 15), false);
        BillingMeterBackfillService.BackfillSummary repeated =
                service.rebuild(LocalDate.of(2026, 11, 14), LocalDate.of(2026, 11, 15), false);

        assertThat(repeated.tenantDays()).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(1) FROM billing_meter_event", Integer.class))
                .isEqualTo(2);
        BillingMeterBackfillService.CoverageReport coverage =
                service.coverage(LocalDate.of(2026, 11, 14), LocalDate.of(2026, 11, 15));
        assertThat(coverage.rows()).hasSize(1);
        BillingMeterBackfillService.CoverageRow row = coverage.rows().get(0);
        assertThat(row.meterCalls()).isEqualTo(row.expectedCalls());
        assertThat(row.meterPromptTokens()).isEqualTo(row.expectedPromptTokens());
        assertThat(row.meterCompletionTokens()).isEqualTo(row.expectedCompletionTokens());
    }

    @Test
    void skipsDaysThatAlreadyHaveRuntimeMeterEvents() {
        // 运行期已经为 11-14 写过真实计量事件，回填再插一次就会把用量算两遍
        jdbc.update(
                "INSERT INTO billing_meter_event (tenant_id, trace_id, calls, prompt_tokens, completion_tokens, "
                        + "source, stat_date) VALUES (1, 'rt-1', 10, 100, 50, 'UNKNOWN', ?)",
                Date.valueOf("2026-11-14"));
        jdbc.update(
                "INSERT INTO billing_meter_daily (tenant_id, stat_date, calls, prompt_tokens, completion_tokens) "
                        + "VALUES (1, ?, 10, 100, 50)",
                Date.valueOf("2026-11-14"));

        BillingMeterBackfillService.BackfillSummary summary =
                service.rebuild(LocalDate.of(2026, 11, 14), LocalDate.of(2026, 11, 14), false);

        assertThat(summary.tenantDays()).isZero();
        assertThat(jdbc.queryForObject(
                        "SELECT calls FROM billing_meter_daily WHERE stat_date = ?", Long.class,
                        Date.valueOf("2026-11-14")))
                .isEqualTo(10L);
        BillingMeterBackfillService.CoverageRow row = service
                .coverage(LocalDate.of(2026, 11, 14), LocalDate.of(2026, 11, 14))
                .rows()
                .get(0);
        assertThat(row.meterCalls()).isEqualTo(row.expectedCalls());
    }
}
