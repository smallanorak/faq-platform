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
}
