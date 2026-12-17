package com.faqplatform.billing.schedule;

import static org.assertj.core.api.Assertions.assertThat;

import com.faqplatform.billing.service.BillingService;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/** 试用到期任务：只降真正过期且在用的 TRIAL，不碰未到期、已降档和停用租户。 */
class TrialExpiryJobTest {

    private JdbcTemplate jdbc;
    private BillingService billing;
    private TrialExpiryJob job;

    @BeforeEach
    void setUp() {
        DriverManagerDataSource ds = new DriverManagerDataSource(
                "jdbc:h2:mem:trial" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
        jdbc = new JdbcTemplate(ds);
        jdbc.execute("CREATE TABLE tenant (id BIGINT PRIMARY KEY, code VARCHAR(64), plan_code VARCHAR(32), "
                + "max_qps INT, max_faq INT, trial_ends_at TIMESTAMP NULL, expire_at TIMESTAMP NULL, "
                + "status VARCHAR(16) DEFAULT 'ENABLED', deleted TINYINT DEFAULT 0)");
        jdbc.execute(
                "CREATE TABLE plan (id BIGINT AUTO_INCREMENT PRIMARY KEY, code VARCHAR(32) UNIQUE, name VARCHAR(64), "
                        + "billing_mode VARCHAR(16), price_cent BIGINT, period VARCHAR(8), included_calls BIGINT, "
                        + "included_tokens BIGINT, overage_calls_cent BIGINT, overage_tokens_cent BIGINT, max_qps INT, "
                        + "max_faq INT, allow_custom_model BOOLEAN, allow_stable_model BOOLEAN DEFAULT FALSE, "
                        + "stable_token_multiplier INT DEFAULT 200, trial_days INT, status VARCHAR(16), sort_no INT, "
                        + "deleted TINYINT DEFAULT 0)");
        jdbc.execute("CREATE TABLE subscription (id BIGINT AUTO_INCREMENT PRIMARY KEY, tenant_id BIGINT, "
                + "plan_code VARCHAR(32), status VARCHAR(16), active_flag TINYINT NULL, start_at TIMESTAMP, end_at TIMESTAMP NULL, "
                + "auto_renew BOOLEAN DEFAULT FALSE, cancel_at_period_end BOOLEAN DEFAULT FALSE, canceled_at TIMESTAMP NULL, created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP, "
                + "updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP, deleted TINYINT DEFAULT 0)");
        jdbc.update("INSERT INTO plan (code, name, billing_mode, price_cent, period, included_calls, included_tokens, "
                + "overage_calls_cent, overage_tokens_cent, max_qps, max_faq, allow_custom_model, trial_days, status, sort_no) "
                + "VALUES ('FREE','免费版','TIME',0,'MONTH',100,10000,0,0,3,200,0,0,'ENABLED',5)");

        Timestamp past = Timestamp.valueOf(LocalDateTime.now().minusDays(1));
        Timestamp future = Timestamp.valueOf(LocalDateTime.now().plusDays(1));
        insertTenant(1, "expired", "TRIAL", past, "ENABLED", 0);
        insertTenant(2, "in-trial", "TRIAL", future, "ENABLED", 0);
        insertTenant(3, "already-free", "FREE", past, "ENABLED", 0);
        insertTenant(4, "disabled", "TRIAL", past, "DISABLED", 0);
        insertTenant(5, "deleted", "TRIAL", past, "ENABLED", 1);

        billing = new BillingService(jdbc);
        job = new TrialExpiryJob(jdbc, billing);
    }

    @Test
    void downgradesOnlyExpiredActiveTrialTenants() {
        job.run();

        assertThat(planCode(1)).isEqualTo("FREE");
        assertThat(maxQps(1)).isEqualTo(3);
        assertThat(maxFaq(1)).isEqualTo(200);
        assertThat(expireAt(1)).isNull();

        assertThat(planCode(2)).isEqualTo("TRIAL");
        assertThat(planCode(3)).isEqualTo("FREE");
        assertThat(planCode(4)).isEqualTo("TRIAL");
        assertThat(planCode(5)).isEqualTo("TRIAL");
    }

    @Test
    void respectsConfiguredTrialPlanCode() {
        jdbc.update(
                "UPDATE tenant SET plan_code = 'PILOT', trial_ends_at = ? WHERE id = 2",
                Timestamp.valueOf(LocalDateTime.now().minusDays(1)));

        new TrialExpiryJob(jdbc, billing, "PILOT").run();

        assertThat(planCode(2)).isEqualTo("FREE");
        assertThat(planCode(1)).isEqualTo("TRIAL");
    }

    @Test
    void expiresOpenSubscriptionWhenDowngrading() {
        jdbc.update("INSERT INTO subscription (tenant_id, plan_code, status, start_at, end_at) "
                + "VALUES (1,'TRIAL','TRIAL',CURRENT_TIMESTAMP,NULL)");

        job.run();

        assertThat(jdbc.queryForObject("SELECT status FROM subscription WHERE tenant_id = 1", String.class))
                .isEqualTo("EXPIRED");
        // 过期订阅不再算当前订阅，否则 currentPlan 会被旧 TRIAL 覆盖
        assertThat(billing.subscription(1L)).isEmpty();
        assertThat(billing.currentPlan(1L).orElseThrow().code()).isEqualTo("FREE");
    }

    @Test
    void doesNothingWhenFreePlanMissing() {
        jdbc.update("DELETE FROM plan WHERE code = 'FREE'");

        job.run();

        assertThat(planCode(1)).isEqualTo("TRIAL");
    }

    private void insertTenant(
            long id, String code, String planCode, Timestamp trialEndsAt, String status, int deleted) {
        jdbc.update(
                "INSERT INTO tenant (id, code, plan_code, max_qps, max_faq, trial_ends_at, status, deleted) "
                        + "VALUES (?,?,?,20,5000,?,?,?)",
                id,
                code,
                planCode,
                trialEndsAt,
                status,
                deleted);
    }

    private String planCode(long id) {
        return jdbc.queryForObject("SELECT plan_code FROM tenant WHERE id = ?", String.class, id);
    }

    private Integer maxQps(long id) {
        return jdbc.queryForObject("SELECT max_qps FROM tenant WHERE id = ?", Integer.class, id);
    }

    private Integer maxFaq(long id) {
        return jdbc.queryForObject("SELECT max_faq FROM tenant WHERE id = ?", Integer.class, id);
    }

    private Timestamp expireAt(long id) {
        return jdbc.queryForObject("SELECT expire_at FROM tenant WHERE id = ?", Timestamp.class, id);
    }
}
