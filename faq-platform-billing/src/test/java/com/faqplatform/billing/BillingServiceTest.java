package com.faqplatform.billing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.faqplatform.billing.service.BillingService;
import com.faqplatform.core.exception.BizException;
import java.sql.Date;
import java.time.YearMonth;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

class BillingServiceTest {

    private JdbcTemplate jdbc;

    private BillingService billing;

    @BeforeEach
    void setUp() {
        DriverManagerDataSource ds = new DriverManagerDataSource(
                "jdbc:h2:mem:bill" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
        jdbc = new JdbcTemplate(ds);
        jdbc.execute("CREATE TABLE tenant (id BIGINT PRIMARY KEY, code VARCHAR(64), plan_code VARCHAR(32), "
                + "max_qps INT, max_faq INT, expire_at TIMESTAMP NULL)");
        jdbc.execute(
                "CREATE TABLE plan (id BIGINT AUTO_INCREMENT PRIMARY KEY, code VARCHAR(32) UNIQUE, name VARCHAR(64), "
                        + "billing_mode VARCHAR(16), price_cent BIGINT, period VARCHAR(8), included_calls BIGINT, "
                        + "included_tokens BIGINT, overage_calls_cent BIGINT, overage_tokens_cent BIGINT, max_qps INT, "
                        + "max_faq INT, allow_custom_model BOOLEAN, allow_stable_model BOOLEAN DEFAULT FALSE, "
                        + "stable_token_multiplier INT DEFAULT 200, trial_days INT, status VARCHAR(16), sort_no INT, deleted TINYINT DEFAULT 0)");
        jdbc.execute("CREATE TABLE subscription (id BIGINT AUTO_INCREMENT PRIMARY KEY, tenant_id BIGINT, "
                + "plan_code VARCHAR(32), status VARCHAR(16), active_flag TINYINT NULL, start_at TIMESTAMP, end_at TIMESTAMP NULL, "
                + "auto_renew BOOLEAN DEFAULT FALSE, cancel_at_period_end BOOLEAN DEFAULT FALSE, canceled_at TIMESTAMP NULL, created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP, "
                + "updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP, deleted TINYINT DEFAULT 0)");
        jdbc.execute(
                "CREATE TABLE ledger_entry (id BIGINT AUTO_INCREMENT PRIMARY KEY, tenant_id BIGINT, type VARCHAR(16), "
                        + "amount_cent BIGINT, balance_after_cent BIGINT, ref_type VARCHAR(32), ref_id VARCHAR(64), "
                        + "idempotency_key VARCHAR(64) UNIQUE, remark VARCHAR(255), created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP)");
        jdbc.execute("CREATE TABLE bill (id BIGINT AUTO_INCREMENT PRIMARY KEY, tenant_id BIGINT, period CHAR(7), "
                + "billing_mode VARCHAR(16), calls BIGINT DEFAULT 0, tokens BIGINT DEFAULT 0, amount_cent BIGINT DEFAULT 0, "
                + "paid_cent BIGINT DEFAULT 0, "
                + "status VARCHAR(16), issued_at TIMESTAMP NULL, paid_at TIMESTAMP NULL, created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP, "
                + "updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP, UNIQUE (tenant_id, period))");
        jdbc.execute(
                "CREATE TABLE bill_item (id BIGINT AUTO_INCREMENT PRIMARY KEY, bill_id BIGINT, item_type VARCHAR(16), "
                        + "quantity BIGINT, unit_price_cent BIGINT, amount_cent BIGINT, created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP)");
        jdbc.execute(
                "CREATE TABLE qa_stat_daily (id BIGINT AUTO_INCREMENT PRIMARY KEY, tenant_id BIGINT, stat_date DATE, "
                        + "total BIGINT DEFAULT 0, faq_hits BIGINT DEFAULT 0, fallbacks BIGINT DEFAULT 0, generated_count BIGINT DEFAULT 0, "
                        + "rejected BIGINT DEFAULT 0, billable_calls BIGINT DEFAULT 0, prompt_tokens BIGINT DEFAULT 0, "
                        + "completion_tokens BIGINT DEFAULT 0, cost_ms_sum BIGINT DEFAULT 0, negative_feedback BIGINT DEFAULT 0)");
        jdbc.execute("CREATE TABLE billing_account (id BIGINT AUTO_INCREMENT PRIMARY KEY, tenant_id BIGINT UNIQUE, "
                + "credit_limit_cent BIGINT DEFAULT 0, spend_cap_cent BIGINT DEFAULT 0, reserved_cent BIGINT DEFAULT 0, "
                + "status VARCHAR(16) DEFAULT 'ENABLED')");
        jdbc.update("INSERT INTO plan (code, name, billing_mode, price_cent, period, included_calls, included_tokens, "
                + "overage_calls_cent, overage_tokens_cent, max_qps, max_faq, allow_custom_model, trial_days, status, sort_no) "
                + "VALUES ('PAYG','按量付费','TRAFFIC',0,NULL,0,0,150,200,20,5000,0,0,'ENABLED',20)");
        jdbc.update("INSERT INTO plan (code, name, billing_mode, price_cent, period, included_calls, included_tokens, "
                + "overage_calls_cent, overage_tokens_cent, max_qps, max_faq, allow_custom_model, trial_days, status, sort_no) "
                + "VALUES ('BASIC','基础版','TIME',9900,'MONTH',20000,2000000,150,200,30,5000,0,0,'ENABLED',30)");
        jdbc.update("INSERT INTO tenant (id, code, plan_code, max_qps, max_faq) VALUES (1,'acme','PAYG',20,5000)");
        billing = new BillingService(jdbc);
    }

    @Test
    void plansAndSubscriptionFallbackToTenantPlan() {
        assertThat(billing.plans()).extracting(BillingService.PlanView::code).containsExactly("PAYG", "BASIC");
        assertThat(billing.currentPlan(1L).orElseThrow().code()).isEqualTo("PAYG");
        assertThat(billing.subscription(1L)).isEmpty();
    }

    @Test
    void creditIsIdempotentAndBalanceFollowsLastRow() {
        assertThat(billing.credit(1L, 1000, "key-1", "ORDER", "P1", "首次充值")).isTrue();
        assertThat(billing.credit(1L, 1000, "key-1", "ORDER", "P1", "重复回调")).isFalse();

        assertThat(billing.balance(1L)).isEqualTo(1000L);
        assertThat(billing.ledger(1L, 1, 10).total()).isEqualTo(1);
    }

    @Test
    void trafficBillChargesByThousand() {
        insertUsage(Date.valueOf("2026-11-02"), 1500, 300, 200, 1500);
        int created = billing.generateBills(YearMonth.of(2026, 11));
        assertThat(created).isEqualTo(1);

        BillingService.BillView bill = billing.bills(1L, 1, 10).items().get(0);
        assertThat(bill.amountCent()).isEqualTo(300L + 200L);
        assertThat(billing.billItems(1L, bill.id()))
                .extracting(BillingService.BillItemView::itemType)
                .containsExactly("CALLS", "TOKENS");
        assertThat(billing.generateBills(YearMonth.of(2026, 11))).isZero();
    }

    @Test
    void timeBillOnlyChargesOverage() {
        jdbc.update("UPDATE tenant SET plan_code = 'BASIC' WHERE id = 1");
        BillingService.PlanView plan = billing.plan("BASIC").orElseThrow();
        billing.activate(1L, plan, 1);
        insertUsage(Date.valueOf("2026-11-03"), 21000, 0, 0, 21000);

        assertThat(billing.generateBills(YearMonth.of(2026, 11))).isEqualTo(1);
        BillingService.BillView bill = billing.bills(1L, 1, 10).items().get(0);
        // 月费已随订阅预付，月结只收 1000 次超额 × 150 分
        assertThat(bill.amountCent()).isEqualTo(150L);
        assertThat(billing.billItems(1L, bill.id()))
                .extracting(BillingService.BillItemView::itemType)
                .containsExactly("OVERAGE_CALLS");
    }

    @Test
    void timeBillWithinQuotaGeneratesNothing() {
        jdbc.update("UPDATE tenant SET plan_code = 'BASIC' WHERE id = 1");
        billing.activate(1L, billing.plan("BASIC").orElseThrow(), 1);
        insertUsage(Date.valueOf("2026-11-03"), 19999, 0, 0, 19999);

        assertThat(billing.generateBills(YearMonth.of(2026, 11))).isZero();
        assertThat(billing.bills(1L, 1, 10).total()).isZero();
    }

    @Test
    void billPaymentDeductsBalanceAndIsIdempotent() {
        insertUsage(Date.valueOf("2026-11-02"), 1500, 0, 0, 1500);
        billing.generateBills(YearMonth.of(2026, 11));
        BillingService.BillView bill = billing.bills(1L, 1, 10).items().get(0);
        assertThat(bill.amountCent()).isEqualTo(300L);
        assertThat(bill.status()).isEqualTo("ISSUED");

        billing.credit(1L, 500, "recharge-1", "ORDER", "P1", "充值");
        BillingService.BillPaymentResult result = billing.payBill(1L, bill.id());

        assertThat(result.paidNow()).isTrue();
        assertThat(result.paidCent()).isEqualTo(300L);
        assertThat(result.balanceCent()).isEqualTo(200L);
        assertThat(billing.balance(1L)).isEqualTo(200L);
        assertThat(billing.hasUnpaidBill(1L)).isFalse();
        assertThat(billing.bills(1L, 1, 10).items().get(0).status()).isEqualTo("PAID");
        assertThat(billing.ledger(1L, 1, 10).items()).anySatisfy(row -> {
            assertThat(row.type()).isEqualTo("CONSUME");
            assertThat(row.amountCent()).isEqualTo(-300L);
        });

        BillingService.BillPaymentResult repeated = billing.payBill(1L, bill.id());
        assertThat(repeated.paidNow()).isFalse();
        assertThat(billing.balance(1L)).isEqualTo(200L);
    }

    @Test
    void billPaymentSupportsPartialAndLeavesUnpaidMarker() {
        insertUsage(Date.valueOf("2026-11-02"), 1500, 0, 0, 1500);
        billing.generateBills(YearMonth.of(2026, 11));
        BillingService.BillView bill = billing.bills(1L, 1, 10).items().get(0);
        billing.credit(1L, 100, "recharge-1", "ORDER", "P1", "充值");

        BillingService.BillPaymentResult partial = billing.payBill(1L, bill.id());

        assertThat(partial.status()).isEqualTo("PARTIAL");
        assertThat(partial.paidCent()).isEqualTo(100L);
        assertThat(partial.balanceCent()).isZero();
        assertThat(billing.hasUnpaidBill(1L)).isTrue();
        assertThat(billing.bills(1L, 1, 10).items().get(0).paidCent()).isEqualTo(100L);
    }

    @Test
    void autoRenewChargesMonthlyFeeAndExtendsSubscription() {
        jdbc.update("UPDATE tenant SET plan_code = 'BASIC' WHERE id = 1");
        billing.activate(1L, billing.plan("BASIC").orElseThrow(), 1);
        billing.setAutoRenew(1L, true);
        billing.credit(1L, 10000, "recharge-1", "ORDER", "P1", "充值");
        long subscriptionId = jdbc.queryForObject(
                "SELECT id FROM subscription WHERE tenant_id = 1 AND status = 'ACTIVE'", Long.class);
        java.time.Instant before = jdbc.queryForObject(
                        "SELECT end_at FROM subscription WHERE id = ?", java.sql.Timestamp.class, subscriptionId)
                .toInstant();

        assertThat(billing.renewSubscription(subscriptionId)).isTrue();

        assertThat(billing.balance(1L)).isEqualTo(100L);
        java.time.Instant after = jdbc.queryForObject(
                        "SELECT end_at FROM subscription WHERE id = ?", java.sql.Timestamp.class, subscriptionId)
                .toInstant();
        assertThat(after).isAfter(before);
        assertThat(billing.renewSubscription(subscriptionId)).isFalse();
        assertThat(billing.balance(1L)).isEqualTo(100L);
    }

    @Test
    void expiredSubscriptionDoesNotOverrideTenantPlan() {
        jdbc.update("INSERT INTO tenant (id, code, plan_code, max_qps, max_faq) VALUES (2,'beta','BASIC',30,5000)");
        jdbc.update("INSERT INTO subscription (tenant_id, plan_code, status, start_at, end_at) "
                + "VALUES (2,'PAYG','EXPIRED',DATE '2026-01-01',DATE '2026-02-01')");

        assertThat(billing.subscription(2L)).isEmpty();
        assertThat(billing.currentPlan(2L).orElseThrow().code()).isEqualTo("BASIC");
    }

    @Test
    void freePlanDoesNotGenerateBill() {
        jdbc.update("INSERT INTO plan (code, name, billing_mode, price_cent, period, included_calls, included_tokens, "
                + "overage_calls_cent, overage_tokens_cent, max_qps, max_faq, allow_custom_model, trial_days, status, sort_no) "
                + "VALUES ('FREE','免费版','TIME',0,'MONTH',100,10000,0,0,3,200,0,0,'ENABLED',5)");
        jdbc.update("UPDATE tenant SET plan_code = 'FREE' WHERE id = 1");
        insertUsage(Date.valueOf("2026-11-05"), 120, 0, 0, 120);

        assertThat(billing.generateBills(YearMonth.of(2026, 11))).isZero();
        assertThat(billing.bills(1L, 1, 10).total()).isZero();
    }

    @Test
    void billDetailRejectsOtherTenant() {
        insertUsage(Date.valueOf("2026-11-03"), 1, 0, 0, 1);
        billing.generateBills(YearMonth.of(2026, 11));
        long billId = billing.bills(1L, 1, 10).items().get(0).id();
        assertThatThrownBy(() -> billing.billItems(2L, billId)).isInstanceOf(BizException.class);
    }

    @Test
    void accountUpdateIsUpsertAndStatusIsVisible() {
        billing.updateAccount(1L, 5000, 20000, "ENABLED");
        billing.updateAccount(1L, 8000, 30000, "SUSPENDED");

        BillingService.AccountView account = billing.account(1L);
        assertThat(account.creditLimitCent()).isEqualTo(8000);
        assertThat(account.spendCapCent()).isEqualTo(30000);
        assertThat(account.status()).isEqualTo("SUSPENDED");
        assertThat(billing.accountStatus(1L)).isEqualTo("SUSPENDED");
    }

    private void insertUsage(Date date, long calls, long prompt, long completion, long billable) {
        jdbc.update(
                "INSERT INTO qa_stat_daily (tenant_id, stat_date, total, faq_hits, fallbacks, generated_count, rejected, "
                        + "billable_calls, prompt_tokens, completion_tokens) VALUES (1, ?, ?, 0, 0, 0, 0, ?, ?, ?)",
                date,
                calls,
                billable,
                prompt,
                completion);
    }
}
