package com.faqplatform.billing.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.faqplatform.core.billing.UsageMeterPort;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

class BillingMeterServiceTest {

    private JdbcTemplate jdbc;
    private BillingMeterService meter;

    @BeforeEach
    void setUp() {
        DriverManagerDataSource ds = new DriverManagerDataSource(
                "jdbc:h2:mem:meter" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
        jdbc = new JdbcTemplate(ds);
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
        meter = new BillingMeterService(jdbc, new BillingService(jdbc));
    }

    @Test
    void sameTraceIsIdempotent() {
        UsageMeterPort.UsageEvent event = new UsageMeterPort.UsageEvent(1L, "trace-1", 1, 100, 50, "GENERATED");

        meter.record(event);
        meter.record(event);

        assertThat(jdbc.queryForObject("SELECT COUNT(1) FROM billing_meter_event", Integer.class))
                .isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT calls FROM billing_meter_daily", Long.class))
                .isEqualTo(1L);
        assertThat(jdbc.queryForObject("SELECT prompt_tokens FROM billing_meter_daily", Long.class))
                .isEqualTo(100L);
        assertThat(jdbc.queryForObject("SELECT completion_tokens FROM billing_meter_daily", Long.class))
                .isEqualTo(50L);
    }

    @Test
    void differentTraceAccumulatesDaily() {
        meter.record(new UsageMeterPort.UsageEvent(1L, "trace-1", 1, 10, 20, "FAQ"));
        meter.record(new UsageMeterPort.UsageEvent(1L, "trace-2", 1, 30, 40, "GENERATED"));

        assertThat(jdbc.queryForObject("SELECT calls FROM billing_meter_daily", Long.class))
                .isEqualTo(2L);
        assertThat(jdbc.queryForObject("SELECT prompt_tokens FROM billing_meter_daily", Long.class))
                .isEqualTo(40L);
        assertThat(jdbc.queryForObject("SELECT completion_tokens FROM billing_meter_daily", Long.class))
                .isEqualTo(60L);
    }

    /** 免费档超额单价为 0，额度用尽应报「套餐额度已用尽」，不能报成「余额不足」。 */
    @Test
    void freePlanExhaustedReportsQuotaExceeded() {
        jdbc.execute("CREATE TABLE plan (id BIGINT AUTO_INCREMENT PRIMARY KEY, code VARCHAR(32), name VARCHAR(64), "
                + "billing_mode VARCHAR(16), price_cent BIGINT, period VARCHAR(16), included_calls BIGINT, "
                + "included_tokens BIGINT, overage_calls_cent BIGINT, overage_tokens_cent BIGINT, max_qps INT, "
                + "max_faq INT, allow_custom_model BOOLEAN, trial_days INT, allow_stable_model BOOLEAN, "
                + "stable_token_multiplier INT, status VARCHAR(16), sort_no INT, deleted TINYINT DEFAULT 0)");
        jdbc.execute("CREATE TABLE subscription (id BIGINT AUTO_INCREMENT PRIMARY KEY, tenant_id BIGINT, "
                + "plan_code VARCHAR(32), status VARCHAR(16), start_at TIMESTAMP, end_at TIMESTAMP, "
                + "auto_renew BOOLEAN, cancel_at_period_end BOOLEAN, canceled_at TIMESTAMP, deleted TINYINT DEFAULT 0)");
        jdbc.execute("CREATE TABLE tenant (id BIGINT PRIMARY KEY, plan_code VARCHAR(32), model_tier VARCHAR(16))");
        jdbc.update("INSERT INTO plan (code, name, billing_mode, price_cent, period, included_calls, included_tokens, "
                + "overage_calls_cent, overage_tokens_cent, max_qps, max_faq, allow_custom_model, trial_days, "
                + "allow_stable_model, stable_token_multiplier, status, sort_no) "
                + "VALUES ('FREE','免费版','TIME',0,'MONTH',2,1000,0,0,5,500,TRUE,0,FALSE,100,'ENABLED',1)");
        jdbc.update("INSERT INTO tenant (id, plan_code, model_tier) VALUES (7,'FREE','BASIC')");

        assertThat(meter.reserve(7L, "trace-before"))
                .isEqualTo(UsageMeterPort.ReserveOutcome.ALLOWED);
        meter.record(new UsageMeterPort.UsageEvent(7L, "trace-1", 1, 10, 10, "FAQ"));
        meter.record(new UsageMeterPort.UsageEvent(7L, "trace-2", 1, 10, 10, "FAQ"));

        assertThat(meter.reserve(7L, "trace-after"))
                .isEqualTo(UsageMeterPort.ReserveOutcome.QUOTA_EXCEEDED);
    }
}
