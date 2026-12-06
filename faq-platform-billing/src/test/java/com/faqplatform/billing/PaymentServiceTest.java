package com.faqplatform.billing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.faqplatform.billing.config.BillingProperties;
import com.faqplatform.billing.payment.ManualPaymentGateway;
import com.faqplatform.billing.payment.MockPaymentGateway;
import com.faqplatform.billing.service.BillingService;
import com.faqplatform.billing.service.PaymentService;
import com.faqplatform.core.exception.BizException;
import com.faqplatform.core.spi.PaymentGateway;
import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

class PaymentServiceTest {

    private JdbcTemplate jdbc;

    private PaymentService payment;

    private BillingService billing;

    private BillingProperties properties;

    @BeforeEach
    void setUp() {
        DriverManagerDataSource ds = new DriverManagerDataSource(
                "jdbc:h2:mem:pay" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
        jdbc = new JdbcTemplate(ds);
        createSchema();
        jdbc.update("INSERT INTO plan (code, name, billing_mode, price_cent, period, included_calls, included_tokens, "
                + "overage_calls_cent, overage_tokens_cent, max_qps, max_faq, allow_custom_model, trial_days, status, sort_no) "
                + "VALUES ('BASIC','基础版','TIME',9900,'MONTH',20000,2000000,150,200,30,5000,0,0,'ENABLED',30)");
        jdbc.update("INSERT INTO tenant (id, code, plan_code, max_qps, max_faq) VALUES (1,'acme','TRIAL',10,500)");
        billing = new BillingService(jdbc);
        properties = new BillingProperties(
                true,
                Duration.ofHours(2),
                "https://console.example.com",
                true,
                "SANDBOX",
                new BillingProperties.Manual("示例银行", "示例公司", "1234", "附言填订单号"));
        List<PaymentGateway> gateways =
                List.of(new ManualPaymentGateway(), new MockPaymentGateway("https://console.example.com"));
        payment = new PaymentService(jdbc, billing, properties, gateways);
    }

    @Test
    void revenueSeparatesRechargeAndSubscription() {
        PaymentService.OrderView recharge = payment.createRecharge(1L, 10000L, "MOCK");
        payment.settleMockOrder(1L, recharge.outTradeNo());
        PaymentService.OrderView subscribe = payment.createSubscribe(1L, "BASIC", 1, "MOCK");
        payment.settleMockOrder(1L, subscribe.outTradeNo());

        PaymentService.RevenueSummary summary = payment.revenue(LocalDate.now().minusDays(1), LocalDate.now());

        assertThat(summary.rechargeCent()).isEqualTo(10000L);
        assertThat(summary.subscriptionCent()).isEqualTo(9900L);
        assertThat(summary.activeSubscriptions())
                .extracting(PaymentService.PlanCount::planCode)
                .containsExactly("BASIC");
    }

    @Test
    void rechargeMockSettlesOnce() {
        PaymentService.OrderView order = payment.createRecharge(1L, 10000L, "MOCK");
        assertThat(order.status()).isEqualTo("PENDING");
        assertThat(order.payUrl()).contains(order.outTradeNo());

        assertThat(payment.settleMockOrder(1L, order.outTradeNo()).status()).isEqualTo("PAID");
        assertThat(payment.settleMockOrder(1L, order.outTradeNo()).status()).isEqualTo("PAID");

        assertThat(jdbc.queryForObject("SELECT COUNT(1) FROM ledger_entry WHERE tenant_id = 1", Integer.class))
                .isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT balance_after_cent FROM ledger_entry WHERE tenant_id = 1", Long.class))
                .isEqualTo(10000L);
        assertThat(payment.find(1L, order.outTradeNo()).orElseThrow().status()).isEqualTo("PAID");
    }

    @Test
    void notifyRejectsPublicMockCallback() {
        PaymentService.OrderView order = payment.createRecharge(1L, 10000L, "MOCK");
        String body = "{\"outTradeNo\":\"" + order.outTradeNo() + "\",\"amountCent\":10000,\"paid\":true}";

        assertThat(payment.notify("MOCK", Map.of(), body)).isFalse();
        assertThat(payment.find(1L, order.outTradeNo()).orElseThrow().status()).isEqualTo("PENDING");
    }

    @Test
    void notifyRejectsAmountMismatch() {
        String[] outTradeNo = new String[1];
        PaymentGateway stub = new PaymentGateway() {
            @Override
            public String channel() {
                return "STUB";
            }

            @Override
            public CreateResult create(CreateRequest request) {
                outTradeNo[0] = request.outTradeNo();
                return new CreateResult("https://pay.example.com/" + request.outTradeNo(), "STUB-1");
            }

            @Override
            public QueryResult query(String outTradeNo) {
                return new QueryResult("PENDING", null, 0L, "pending");
            }

            @Override
            public NotifyResult verifyNotify(Map<String, String> headers, String body) {
                return new NotifyResult(true, true, outTradeNo[0], "STUB-1", 1L, "ok");
            }
        };
        PaymentService withStub = new PaymentService(jdbc, billing, properties, List.of(stub));
        PaymentService.OrderView order = withStub.createRecharge(1L, 10000L, "STUB");

        assertThat(withStub.notify("STUB", Map.of(), "{}")).isFalse();
        assertThat(withStub.find(1L, order.outTradeNo()).orElseThrow().status()).isEqualTo("PENDING");
        assertThat(jdbc.queryForObject("SELECT COUNT(1) FROM ledger_entry", Integer.class))
                .isZero();
    }

    @Test
    void subscribeActivatesPlanAndTenantQuota() {
        PaymentService.OrderView order = payment.createSubscribe(1L, "BASIC", 1, "MOCK");
        assertThat(order.amountCent()).isEqualTo(9900L);

        assertThat(payment.settleMockOrder(1L, order.outTradeNo()).status()).isEqualTo("PAID");

        assertThat(jdbc.queryForObject(
                        "SELECT plan_code FROM subscription WHERE tenant_id = 1 AND status = 'ACTIVE'", String.class))
                .isEqualTo("BASIC");
        assertThat(jdbc.queryForObject("SELECT plan_code FROM tenant WHERE id = 1", String.class))
                .isEqualTo("BASIC");
        assertThat(jdbc.queryForObject("SELECT max_qps FROM tenant WHERE id = 1", Integer.class))
                .isEqualTo(30);
        assertThat(jdbc.queryForObject("SELECT balance_after_cent FROM ledger_entry", Long.class))
                .isZero();
    }

    @Test
    void manualOrderNeedsOperatorConfirm() {
        PaymentService.OrderView order = payment.createRecharge(1L, 5000L, "MANUAL");
        assertThat(order.payUrl()).isNull();
        assertThat(order.manual()).isNotNull();

        PaymentService.OrderView paid = payment.confirmManual(order.outTradeNo(), "ops");
        assertThat(paid.status()).isEqualTo("PAID");
        assertThatThrownBy(() -> payment.confirmManual(order.outTradeNo(), "ops"))
                .isInstanceOf(BizException.class);
        assertThat(jdbc.queryForObject("SELECT balance_after_cent FROM ledger_entry", Long.class))
                .isEqualTo(5000L);
    }

    @Test
    void rejectsUnknownChannelAndTrafficSubscribe() {
        assertThatThrownBy(() -> payment.createRecharge(1L, 1000L, "WECHAT")).isInstanceOf(BizException.class);
        assertThatThrownBy(() -> payment.createSubscribe(1L, "PAYG", 1, "MOCK")).isInstanceOf(BizException.class);
    }

    @Test
    void compensatesStalePendingThroughGatewayQuery() {
        PaymentGateway stub = new PaymentGateway() {
            @Override
            public String channel() {
                return "STUB";
            }

            @Override
            public CreateResult create(CreateRequest request) {
                return new CreateResult(
                        "https://pay.example.com/" + request.outTradeNo(), "STUB-" + request.outTradeNo());
            }

            @Override
            public QueryResult query(String outTradeNo) {
                return new QueryResult("PAID", "STUB-TRADE", 1000L, "ok");
            }

            @Override
            public NotifyResult verifyNotify(Map<String, String> headers, String body) {
                return new NotifyResult(false, false, null, null, 0L, "unsupported");
            }
        };
        PaymentService withStub = new PaymentService(jdbc, billing, properties, List.of(stub));
        PaymentService.OrderView order = withStub.createRecharge(1L, 1000L, "STUB");
        jdbc.update(
                "UPDATE payment_order SET created_at = ? WHERE out_trade_no = ?",
                java.sql.Timestamp.valueOf(java.time.LocalDateTime.now().minusMinutes(10)),
                order.outTradeNo());

        assertThat(withStub.syncStalePending(5, 10)).isEqualTo(1);
        assertThat(withStub.find(1L, order.outTradeNo()).orElseThrow().status()).isEqualTo("PAID");
        assertThat(jdbc.queryForObject("SELECT balance_after_cent FROM ledger_entry", Long.class))
                .isEqualTo(1000L);
    }

    @Test
    void closesExpiredPendingOrders() {
        PaymentService.OrderView order = payment.createRecharge(1L, 1000L, "MOCK");
        jdbc.update(
                "UPDATE payment_order SET expire_at = ? WHERE out_trade_no = ?",
                java.sql.Timestamp.valueOf(java.time.LocalDateTime.now().minusMinutes(1)),
                order.outTradeNo());

        assertThat(payment.closeExpired()).isEqualTo(1);
        assertThat(payment.find(1L, order.outTradeNo()).orElseThrow().status()).isEqualTo("CLOSED");
    }

    @Test
    void createFailureLeavesTraceableFailedOrder() {
        PaymentGateway stub = new PaymentGateway() {
            @Override
            public String channel() {
                return "STUB";
            }

            @Override
            public CreateResult create(CreateRequest request) {
                throw new IllegalStateException("渠道不可用");
            }

            @Override
            public QueryResult query(String outTradeNo) {
                return new QueryResult("UNKNOWN", null, 0L, "unknown");
            }

            @Override
            public NotifyResult verifyNotify(Map<String, String> headers, String body) {
                return new NotifyResult(false, false, null, null, 0L, "unsupported");
            }
        };
        PaymentService withStub = new PaymentService(jdbc, billing, properties, List.of(stub));

        assertThatThrownBy(() -> withStub.createRecharge(1L, 1000L, "STUB")).isInstanceOf(IllegalStateException.class);
        assertThat(jdbc.queryForObject("SELECT COUNT(1) FROM payment_order", Integer.class))
                .isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT status FROM payment_order", String.class))
                .isEqualTo("FAILED");
    }

    @Test
    void latePaymentAfterCloseStillSettlesAndMarksFlag() {
        String[] outTradeNo = new String[1];
        PaymentGateway stub = new PaymentGateway() {
            @Override
            public String channel() {
                return "STUB";
            }

            @Override
            public CreateResult create(CreateRequest request) {
                outTradeNo[0] = request.outTradeNo();
                return new CreateResult("https://pay.example.com/" + request.outTradeNo(), "STUB-1");
            }

            @Override
            public QueryResult query(String outTradeNo) {
                return new QueryResult("PAID", "STUB-1", 1000L, "paid");
            }

            @Override
            public NotifyResult verifyNotify(Map<String, String> headers, String body) {
                return new NotifyResult(true, true, outTradeNo[0], "STUB-1", 1000L, "ok");
            }
        };
        PaymentService withStub = new PaymentService(jdbc, billing, properties, List.of(stub));
        PaymentService.OrderView order = withStub.createRecharge(1L, 1000L, "STUB");
        jdbc.update(
                "UPDATE payment_order SET expire_at = ? WHERE out_trade_no = ?",
                java.sql.Timestamp.valueOf(java.time.LocalDateTime.now().minusMinutes(1)),
                order.outTradeNo());

        assertThat(withStub.closeExpired()).isEqualTo(1);
        assertThat(withStub.find(1L, order.outTradeNo()).orElseThrow().status()).isEqualTo("CLOSED");
        assertThat(withStub.notify("STUB", Map.of(), "{}")).isTrue();
        assertThat(withStub.find(1L, order.outTradeNo()).orElseThrow().status()).isEqualTo("PAID");
        assertThat(jdbc.queryForObject("SELECT late_paid FROM payment_order", Boolean.class))
                .isTrue();
        assertThat(jdbc.queryForObject("SELECT balance_after_cent FROM ledger_entry", Long.class))
                .isEqualTo(1000L);
    }

    @Test
    void billCheckoutPaysBillWithoutCreditingBalance() {
        jdbc.update("INSERT INTO bill (tenant_id, period, billing_mode, calls, tokens, amount_cent, paid_cent, status) "
                + "VALUES (1, '2026-11', 'TRAFFIC', 1, 0, 1000, 0, 'ISSUED')");
        long billId = jdbc.queryForObject("SELECT id FROM bill", Long.class);

        PaymentService.OrderView order = payment.createBillPayment(1L, billId, "MOCK");
        assertThat(order.scene()).isEqualTo("BILL");
        assertThat(order.amountCent()).isEqualTo(1000L);
        assertThat(order.subject()).isEqualTo("账单支付");

        payment.settleMockOrder(1L, order.outTradeNo());

        assertThat(jdbc.queryForObject("SELECT status FROM bill WHERE id = ?", String.class, billId))
                .isEqualTo("PAID");
        assertThat(billing.balance(1L)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(1) FROM ledger_entry", Integer.class))
                .isZero();
    }

    @Test
    void secondBillCheckoutCreditsOverpaymentToBalance() {
        jdbc.update("INSERT INTO bill (tenant_id, period, billing_mode, calls, tokens, amount_cent, paid_cent, status) "
                + "VALUES (1, '2026-11', 'TRAFFIC', 1, 0, 1000, 0, 'ISSUED')");
        long billId = jdbc.queryForObject("SELECT id FROM bill", Long.class);
        PaymentService.OrderView first = payment.createBillPayment(1L, billId, "MOCK");
        PaymentService.OrderView second = payment.createBillPayment(1L, billId, "MOCK");

        payment.settleMockOrder(1L, first.outTradeNo());
        payment.settleMockOrder(1L, second.outTradeNo());

        assertThat(jdbc.queryForObject("SELECT status FROM bill WHERE id = ?", String.class, billId))
                .isEqualTo("PAID");
        assertThat(jdbc.queryForObject("SELECT paid_cent FROM bill WHERE id = ?", Long.class, billId))
                .isEqualTo(1000L);
        assertThat(billing.balance(1L)).isEqualTo(1000L);
        assertThat(jdbc.queryForObject(
                        "SELECT amount_cent FROM ledger_entry WHERE idempotency_key = ?",
                        Long.class,
                        "bill-overpay:" + second.outTradeNo()))
                .isEqualTo(1000L);
    }

    @Test
    void refundRechargeDeductsBalanceAndMarksPartialRefund() {
        PaymentService.OrderView order = payment.createRecharge(1L, 1000L, "MOCK");
        payment.settleMockOrder(1L, order.outTradeNo());

        PaymentService.RefundView refund = payment.refundByPlatform(order.outTradeNo(), 400L, "用户申请", "tester");

        assertThat(refund.status()).isEqualTo("SUCCESS");
        assertThat(payment.find(1L, order.outTradeNo()).orElseThrow().refundCent())
                .isEqualTo(400L);
        assertThat(payment.find(1L, order.outTradeNo()).orElseThrow().status()).isEqualTo("PARTIAL_REFUND");
        assertThat(billing.balance(1L)).isEqualTo(600L);
        assertThat(jdbc.queryForObject(
                        "SELECT amount_cent FROM ledger_entry WHERE idempotency_key = ?",
                        Long.class,
                        "refund:" + refund.outRefundNo()))
                .isEqualTo(-400L);
    }

    @Test
    void refundBillReopensBillWithoutCreditingBalance() {
        jdbc.update("INSERT INTO bill (tenant_id, period, billing_mode, calls, tokens, amount_cent, paid_cent, status) "
                + "VALUES (1, '2026-11', 'TRAFFIC', 1, 0, 1000, 0, 'ISSUED')");
        long billId = jdbc.queryForObject("SELECT id FROM bill", Long.class);
        PaymentService.OrderView order = payment.createBillPayment(1L, billId, "MOCK");
        payment.settleMockOrder(1L, order.outTradeNo());

        payment.refundByPlatform(order.outTradeNo(), 300L, "账单多收", "tester");

        assertThat(jdbc.queryForObject("SELECT paid_cent FROM bill WHERE id = ?", Long.class, billId))
                .isEqualTo(700L);
        assertThat(jdbc.queryForObject("SELECT status FROM bill WHERE id = ?", String.class, billId))
                .isEqualTo("PARTIAL");
        assertThat(billing.balance(1L)).isZero();
    }

    @Test
    void refundRejectsSubscriptionOrder() {
        PaymentService.OrderView order = payment.createSubscribe(1L, "BASIC", 1, "MOCK");
        payment.settleMockOrder(1L, order.outTradeNo());

        assertThatThrownBy(() -> payment.refundByPlatform(order.outTradeNo(), 100L, "退订", "tester"))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("订阅退款");
    }

    @Test
    void reconcileReportsBothSidesOfMissingLinks() {
        jdbc.update("INSERT INTO payment_order (tenant_id, scene, channel, amount_cent, status, out_trade_no) "
                + "VALUES (1, 'RECHARGE', 'MOCK', 1000, 'PAID', 'P-ORPHAN')");
        jdbc.update("INSERT INTO ledger_entry (tenant_id, type, amount_cent, balance_after_cent, ref_type, ref_id, "
                + "idempotency_key) VALUES (1, 'RECHARGE', 1000, 1000, 'ORDER', 'P-GHOST', 'P-GHOST')");

        PaymentService.ReconcileReport report = payment.reconcile();

        assertThat(report.rechargeMissingLedger()).isEqualTo(1);
        assertThat(report.ledgerWithoutOrder()).isEqualTo(1);
        assertThat(report.healthy()).isFalse();
    }

    private void createSchema() {
        jdbc.execute("CREATE TABLE tenant (id BIGINT PRIMARY KEY, code VARCHAR(64), plan_code VARCHAR(32), "
                + "max_qps INT, max_faq INT, expire_at TIMESTAMP NULL)");
        jdbc.execute(
                "CREATE TABLE plan (id BIGINT AUTO_INCREMENT PRIMARY KEY, code VARCHAR(32) UNIQUE, name VARCHAR(64), "
                        + "billing_mode VARCHAR(16), price_cent BIGINT, period VARCHAR(8), included_calls BIGINT, "
                        + "included_tokens BIGINT, overage_calls_cent BIGINT, overage_tokens_cent BIGINT, max_qps INT, "
                        + "max_faq INT, allow_custom_model BOOLEAN, trial_days INT, status VARCHAR(16), sort_no INT, deleted TINYINT DEFAULT 0)");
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
                + "paid_cent BIGINT DEFAULT 0, status VARCHAR(16), issued_at TIMESTAMP NULL, paid_at TIMESTAMP NULL, "
                + "created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP, "
                + "updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP, UNIQUE (tenant_id, period))");
        jdbc.execute(
                "CREATE TABLE bill_item (id BIGINT AUTO_INCREMENT PRIMARY KEY, bill_id BIGINT, item_type VARCHAR(16), "
                        + "quantity BIGINT, unit_price_cent BIGINT, amount_cent BIGINT, created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP)");
        jdbc.execute(
                "CREATE TABLE payment_order (id BIGINT AUTO_INCREMENT PRIMARY KEY, tenant_id BIGINT, bill_id BIGINT NULL, "
                        + "scene VARCHAR(16), plan_code VARCHAR(32) NULL, period_months INT DEFAULT 1, channel VARCHAR(16), "
                        + "amount_cent BIGINT, status VARCHAR(16), out_trade_no VARCHAR(64) UNIQUE, channel_trade_no VARCHAR(64) NULL, "
                        + "pay_url VARCHAR(512) NULL, expire_at TIMESTAMP NULL, paid_at TIMESTAMP NULL, "
                        + "refund_cent BIGINT DEFAULT 0, refunded_at TIMESTAMP NULL, "
                        + "late_paid BOOLEAN DEFAULT FALSE, "
                        + "created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP, updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP)");
        jdbc.execute("CREATE TABLE payment_refund (id BIGINT AUTO_INCREMENT PRIMARY KEY, tenant_id BIGINT, "
                + "out_trade_no VARCHAR(64), out_refund_no VARCHAR(64) UNIQUE, channel VARCHAR(16), amount_cent BIGINT, "
                + "total_cent BIGINT, reason VARCHAR(255), status VARCHAR(16), channel_refund_no VARCHAR(64), "
                + "operator VARCHAR(64), error_msg VARCHAR(255), created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP, "
                + "updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP)");
        jdbc.execute("CREATE TABLE payment_notify_log (id BIGINT AUTO_INCREMENT PRIMARY KEY, channel VARCHAR(16), "
                + "out_trade_no VARCHAR(64), body CLOB, signature_ok BOOLEAN, processed BOOLEAN, error_msg VARCHAR(255), "
                + "created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP)");
    }
}
