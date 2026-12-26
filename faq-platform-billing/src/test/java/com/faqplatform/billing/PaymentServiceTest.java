package com.faqplatform.billing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.faqplatform.billing.config.BillingProperties;
import com.faqplatform.billing.payment.ManualPaymentGateway;
import com.faqplatform.billing.payment.MockPaymentGateway;
import com.faqplatform.billing.service.BillingService;
import com.faqplatform.billing.service.PaymentService;
import com.faqplatform.billing.service.RefundService;
import com.faqplatform.billing.service.RefundTxService;
import com.faqplatform.core.exception.BizException;
import com.faqplatform.core.spi.PaymentGateway;
import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

class PaymentServiceTest {

    private JdbcTemplate jdbc;

    private PaymentService payment;

    private BillingService billing;

    private RefundService refundService;

    private BillingProperties properties;

    @BeforeEach
    void setUp() {
        DriverManagerDataSource ds = new DriverManagerDataSource(
                "jdbc:h2:mem:pay" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000", "sa", "");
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
        RefundService refundService = new RefundService(new RefundTxService(jdbc, billing), gateways, jdbc);
        this.refundService = refundService;
        payment = new PaymentService(jdbc, billing, properties, gateways, refundService);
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
        PaymentService withStub = newPaymentService(List.of(stub));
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
        // 运营重复点核销要幂等：返回同一笔已支付订单，既不报错也不重复入账
        PaymentService.OrderView again = payment.confirmManual(order.outTradeNo(), "ops");
        assertThat(again.outTradeNo()).isEqualTo(paid.outTradeNo());
        assertThat(again.status()).isEqualTo("PAID");
        assertThat(jdbc.queryForObject("SELECT balance_after_cent FROM ledger_entry", Long.class))
                .isEqualTo(5000L);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM ledger_entry", Long.class)).isEqualTo(1L);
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
        PaymentService withStub = newPaymentService(List.of(stub));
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
        PaymentService withStub = newPaymentService(List.of(stub));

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
        PaymentService withStub = newPaymentService(List.of(stub));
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
        payment.refundByPlatform(order.outTradeNo(), 300L, "账单多收", "tester");

        assertThat(jdbc.queryForObject("SELECT paid_cent FROM bill WHERE id = ?", Long.class, billId))
                .isEqualTo(700L);
        assertThat(jdbc.queryForObject("SELECT COUNT(1) FROM bill_refund", Integer.class))
                .isEqualTo(1);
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
    void refundIsIdempotentByIdempotencyKey() {
        PaymentService.OrderView order = payment.createRecharge(1L, 1000L, "MOCK");
        payment.settleMockOrder(1L, order.outTradeNo());

        PaymentService.RefundView first =
                refundService.refundByPlatform(order.outTradeNo(), 400L, "用户申请", "tester", "refund-key-1");
        PaymentService.RefundView second =
                refundService.refundByPlatform(order.outTradeNo(), 400L, "用户申请", "tester", "refund-key-1");

        assertThat(second.outRefundNo()).isEqualTo(first.outRefundNo());
        assertThat(second.status()).isEqualTo("SUCCESS");
        assertThat(jdbc.queryForObject(
                        "SELECT COUNT(1) FROM payment_refund WHERE out_trade_no = ?",
                        Integer.class,
                        order.outTradeNo()))
                .isEqualTo(1);
        assertThat(billing.balance(1L)).isEqualTo(600L);
        assertThat(jdbc.queryForObject(
                        "SELECT COUNT(1) FROM ledger_entry WHERE idempotency_key = ?",
                        Integer.class,
                        "refund:" + first.outRefundNo()))
                .isEqualTo(1);
    }

    @Test
    void unknownChannelRefundKeepsReservationAndBlocksSecondRefund() {
        PaymentGateway failingGateway = new PaymentGateway() {
            @Override
            public String channel() {
                return "MOCK";
            }

            @Override
            public CreateResult create(CreateRequest request) {
                return new CreateResult("https://console.example.com/pay/" + request.outTradeNo(), null);
            }

            @Override
            public QueryResult query(String outTradeNo) {
                return new QueryResult("UNKNOWN", null, 0L, "unknown");
            }

            @Override
            public RefundResult refund(RefundRequest request) {
                throw new IllegalStateException("渠道超时");
            }

            @Override
            public NotifyResult verifyNotify(Map<String, String> headers, String body) {
                return new NotifyResult(false, false, null, null, 0L, "unsupported");
            }
        };
        PaymentService withFailingRefund = newPaymentService(List.of(failingGateway));
        RefundService failingRefundService =
                new RefundService(new RefundTxService(jdbc, billing), List.of(failingGateway), jdbc);
        PaymentService.OrderView order = withFailingRefund.createRecharge(1L, 1000L, "MOCK");
        withFailingRefund.settleMockOrder(1L, order.outTradeNo());

        PaymentService.RefundView first =
                failingRefundService.refundByPlatform(order.outTradeNo(), 600L, "用户申请", "tester", "unknown-key");
        assertThat(first.status()).isEqualTo("UNKNOWN");
        assertThat(jdbc.queryForObject(
                        "SELECT refunding_cent FROM payment_order WHERE out_trade_no = ?",
                        Long.class,
                        order.outTradeNo()))
                .isEqualTo(600L);

        assertThatThrownBy(() -> failingRefundService.refundByPlatform(
                        order.outTradeNo(), 500L, "再次退款", "tester", "unknown-key-2"))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("退款金额需在 1 到 400 分之间");
        assertThat(jdbc.queryForObject(
                        "SELECT COUNT(1) FROM payment_refund WHERE out_trade_no = ?",
                        Integer.class,
                        order.outTradeNo()))
                .isEqualTo(1);
    }

    @Test
    void channelFailureReleasesOrderAndBalanceReservation() {
        PaymentGateway rejectingGateway = new PaymentGateway() {
            @Override
            public String channel() {
                return "MOCK";
            }

            @Override
            public CreateResult create(CreateRequest request) {
                return new CreateResult("https://console.example.com/pay/" + request.outTradeNo(), null);
            }

            @Override
            public QueryResult query(String outTradeNo) {
                return new QueryResult("UNKNOWN", null, 0L, "unknown");
            }

            @Override
            public RefundResult refund(RefundRequest request) {
                return new RefundResult(false, null, "渠道拒绝");
            }

            @Override
            public NotifyResult verifyNotify(Map<String, String> headers, String body) {
                return new NotifyResult(false, false, null, null, 0L, "unsupported");
            }
        };
        PaymentService withRejectingRefund = newPaymentService(List.of(rejectingGateway));
        RefundService rejectingRefundService =
                new RefundService(new RefundTxService(jdbc, billing), List.of(rejectingGateway), jdbc);
        PaymentService.OrderView order = withRejectingRefund.createRecharge(1L, 1000L, "MOCK");
        withRejectingRefund.settleMockOrder(1L, order.outTradeNo());

        assertThatThrownBy(() -> rejectingRefundService.refundByPlatform(
                        order.outTradeNo(), 400L, "用户申请", "tester", "reject-key"))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("渠道退款失败");
        assertThat(jdbc.queryForObject(
                        "SELECT refunding_cent FROM payment_order WHERE out_trade_no = ?",
                        Long.class,
                        order.outTradeNo()))
                .isZero();
        assertThat(jdbc.queryForObject(
                        "SELECT COUNT(1) FROM billing_reservation WHERE tenant_id = 1 AND status = 'RESERVED'",
                        Integer.class))
                .isZero();
        assertThat(billing.balance(1L)).isEqualTo(1000L);
    }

    @Test
    void applyBillRefundUpsertsMissingHistoricalRecord() {
        jdbc.update("INSERT INTO bill (tenant_id, period, billing_mode, calls, tokens, amount_cent, paid_cent, status) "
                + "VALUES (1, '2026-11', 'TRAFFIC', 1, 0, 1000, 1000, 'PAID')");
        long billId = jdbc.queryForObject("SELECT id FROM bill", Long.class);

        long reversed = billing.applyBillRefund(1L, billId, "R-missing", 300L);

        assertThat(reversed).isEqualTo(300L);
        assertThat(jdbc.queryForObject("SELECT paid_cent FROM bill WHERE id = ?", Long.class, billId))
                .isEqualTo(700L);
        assertThat(jdbc.queryForObject(
                        "SELECT status FROM bill_refund WHERE out_refund_no = ?", String.class, "R-missing"))
                .isEqualTo("APPLIED");
    }

    @Test
    void refundWithoutIdempotencyKeyDeduplicatesWithinWindow() {
        PaymentService.OrderView order = payment.createRecharge(1L, 1000L, "MOCK");
        payment.settleMockOrder(1L, order.outTradeNo());

        PaymentService.RefundView first = payment.refundByPlatform(order.outTradeNo(), 400L, "用户申请", "tester");
        PaymentService.RefundView second = payment.refundByPlatform(order.outTradeNo(), 400L, "用户申请", "tester");

        assertThat(second.outRefundNo()).isEqualTo(first.outRefundNo());
        assertThat(billing.balance(1L)).isEqualTo(600L);
        assertThat(jdbc.queryForObject(
                        "SELECT COUNT(1) FROM payment_refund WHERE out_trade_no = ?",
                        Integer.class,
                        order.outTradeNo()))
                .isEqualTo(1);
    }

    @Test
    void retryChannelSuccessOnlyAppliesLocalRefund() {
        PaymentService.OrderView order = payment.createRecharge(1L, 1000L, "MOCK");
        payment.settleMockOrder(1L, order.outTradeNo());
        insertRefund(order.outTradeNo(), "R-CHANNEL-SUCCESS", 400L, "CHANNEL_SUCCESS", 0, "MOCK");

        RefundService service = refundServiceWith(new MockPaymentGateway(""));
        PaymentService.RefundView view = service.retry("R-CHANNEL-SUCCESS", "tester");

        assertThat(view.status()).isEqualTo("SUCCESS");
        assertThat(billing.balance(1L)).isEqualTo(600L);
        assertThat(jdbc.queryForObject(
                        "SELECT refund_cent FROM payment_order WHERE out_trade_no = ?", Long.class, order.outTradeNo()))
                .isEqualTo(400L);
        assertThat(service.retry("R-CHANNEL-SUCCESS", "tester").status()).isEqualTo("SUCCESS");
    }

    @Test
    void retryUnknownQueriesChannelAndAppliesWhenChannelSucceeded() {
        PaymentService.OrderView order = payment.createRecharge(1L, 1000L, "MOCK");
        payment.settleMockOrder(1L, order.outTradeNo());
        insertRefund(order.outTradeNo(), "R-QUERY-SUCCESS", 300L, "UNKNOWN", 0, "MOCK");

        MockPaymentGateway gateway = new MockPaymentGateway("") {
            @Override
            public RefundQueryResult queryRefund(RefundQueryRequest request) {
                return new RefundQueryResult("SUCCESS", "CH-1", "ok");
            }
        };
        PaymentService.RefundView view = refundServiceWith(gateway).retry("R-QUERY-SUCCESS", "tester");

        assertThat(view.status()).isEqualTo("SUCCESS");
        assertThat(billing.balance(1L)).isEqualTo(700L);
    }

    @Test
    void retryKeepsUnknownWhenQueryCannotDecide() {
        PaymentService.OrderView order = payment.createRecharge(1L, 1000L, "MOCK");
        payment.settleMockOrder(1L, order.outTradeNo());
        insertRefund(order.outTradeNo(), "R-QUERY-UNKNOWN", 200L, "UNKNOWN", 0, "MOCK");

        MockPaymentGateway gateway = new MockPaymentGateway("") {
            @Override
            public RefundQueryResult queryRefund(RefundQueryRequest request) {
                return new RefundQueryResult("UNKNOWN", null, "processing");
            }
        };
        PaymentService.RefundView view = refundServiceWith(gateway).retry("R-QUERY-UNKNOWN", "tester");

        assertThat(view.status()).isEqualTo("UNKNOWN");
        assertThat(view.attempts()).isEqualTo(1);
        assertThat(view.nextRetryAt()).isNotNull();
    }

    @Test
    void retryMovesExhaustedOrMissingChannelToManualReview() {
        PaymentService.OrderView order = payment.createRecharge(1L, 1000L, "MOCK");
        payment.settleMockOrder(1L, order.outTradeNo());
        insertRefund(order.outTradeNo(), "R-EXHAUSTED", 100L, "UNKNOWN", 10, "MOCK");
        insertRefund(order.outTradeNo(), "R-NO-CHANNEL", 100L, "UNKNOWN", 0, "NOPE");

        assertThat(refundServiceWith(new MockPaymentGateway(""))
                        .retry("R-EXHAUSTED", "tester")
                        .status())
                .isEqualTo("MANUAL_REVIEW");
        assertThat(refundServiceWith(new MockPaymentGateway(""))
                        .retry("R-NO-CHANNEL", "tester")
                        .status())
                .isEqualTo("MANUAL_REVIEW");
    }

    @Test
    void resolveManualReleasesReservation() {
        PaymentService.OrderView order = payment.createRecharge(1L, 1000L, "MOCK");
        payment.settleMockOrder(1L, order.outTradeNo());
        insertRefund(order.outTradeNo(), "R-MANUAL", 100L, "MANUAL_REVIEW", 0, "MOCK");
        jdbc.update("INSERT INTO billing_reservation (tenant_id, trace_id, kind, reserved_cent, status, expires_at) "
                + "VALUES (1, 'refund:R-MANUAL', 'REFUND', 100, 'RESERVED', CURRENT_TIMESTAMP)");

        PaymentService.RefundView view =
                refundServiceWith(new MockPaymentGateway("")).resolveManual("R-MANUAL", "second", "渠道确认未退款");

        assertThat(view.status()).isEqualTo("FAILED");
        assertThat(jdbc.queryForObject(
                        "SELECT refunding_cent FROM payment_order WHERE out_trade_no = ?",
                        Long.class,
                        order.outTradeNo()))
                .isZero();
        assertThat(jdbc.queryForObject(
                        "SELECT status FROM billing_reservation WHERE trace_id = 'refund:R-MANUAL'", String.class))
                .isEqualTo("RELEASED");
    }

    @Test
    void retryDueProcessesDueUnknownRefunds() {
        PaymentService.OrderView order = payment.createRecharge(1L, 1000L, "MOCK");
        payment.settleMockOrder(1L, order.outTradeNo());
        insertRefund(order.outTradeNo(), "R-DUE", 100L, "UNKNOWN", 0, "MOCK");

        MockPaymentGateway gateway = new MockPaymentGateway("") {
            @Override
            public RefundQueryResult queryRefund(RefundQueryRequest request) {
                return new RefundQueryResult("SUCCESS", "CH-DUE", "ok");
            }
        };

        assertThat(refundServiceWith(gateway).retryDue(10)).isEqualTo(1);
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

    @Test
    void refundMetricsExposeOpenCountAndChannelErrors() {
        PaymentService.OrderView order = payment.createRecharge(1L, 1000L, "MOCK");
        payment.settleMockOrder(1L, order.outTradeNo());
        io.micrometer.core.instrument.simple.SimpleMeterRegistry registry =
                new io.micrometer.core.instrument.simple.SimpleMeterRegistry();
        PaymentGateway failing = new MockPaymentGateway("") {
            @Override
            public RefundResult refund(RefundRequest request) {
                throw new IllegalStateException("channel timeout");
            }
        };
        RefundService service =
                new RefundService(new RefundTxService(jdbc, billing), List.of(failing), jdbc, registry, null);

        PaymentService.RefundView view = service.refund(1L, order.outTradeNo(), 100L, "指标测试", "operator", "metric-1");

        assertThat(view.status()).isEqualTo("UNKNOWN");
        assertThat(registry.get("faq_refund_channel_errors_total")
                        .tag("channel", "MOCK")
                        .counter()
                        .count())
                .isEqualTo(1.0);
        assertThat(registry.get("faq_refund_pending_count")
                        .tag("status", "UNKNOWN")
                        .gauge()
                        .value())
                .isEqualTo(1.0);
        assertThat(registry.get("faq_refund_oldest_age_seconds").gauge().value())
                .isGreaterThanOrEqualTo(0.0);
    }

    @Test
    void retryDueMovesStalePendingToUnknown() {
        PaymentService.OrderView order = payment.createRecharge(1L, 1000L, "MOCK");
        payment.settleMockOrder(1L, order.outTradeNo());
        insertRefund(order.outTradeNo(), "R-STALE", 100L, "PENDING", 0, "MOCK");
        jdbc.update(
                "UPDATE payment_refund SET last_attempt_at = ? WHERE out_refund_no = 'R-STALE'",
                java.sql.Timestamp.valueOf(java.time.LocalDateTime.now().minusMinutes(10)));

        MockPaymentGateway gateway = new MockPaymentGateway("") {
            @Override
            public RefundQueryResult queryRefund(RefundQueryRequest request) {
                return new RefundQueryResult("UNKNOWN", null, "processing");
            }
        };

        assertThat(refundServiceWith(gateway).retryDue(10)).isEqualTo(1);
        PaymentService.RefundView view = refundService.find("R-STALE");
        assertThat(view.status()).isEqualTo("UNKNOWN");
        assertThat(view.attempts()).isGreaterThanOrEqualTo(1);
    }

    @Test
    void concurrentRefundsSameOrderOnlyOneReserves() throws Exception {
        PaymentService.OrderView order = payment.createRecharge(1L, 1000L, "MOCK");
        payment.settleMockOrder(1L, order.outTradeNo());
        AtomicInteger channelCalls = new AtomicInteger();
        PaymentGateway counting = new MockPaymentGateway("") {
            @Override
            public RefundResult refund(RefundRequest request) {
                channelCalls.incrementAndGet();
                return super.refund(request);
            }
        };
        RefundService concurrent = refundServiceWith(counting);
        int threads = 20;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<String>> futures = new java.util.ArrayList<>();
        for (int i = 0; i < threads; i++) {
            int index = i;
            futures.add(pool.submit(() -> {
                ready.countDown();
                start.await();
                try {
                    concurrent.refund(1L, order.outTradeNo(), 1000L, "并发测试", "operator", "race-" + index);
                    return "OK";
                } catch (BizException ex) {
                    return ex.errorCode().name();
                }
            }));
        }
        assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
        start.countDown();
        List<String> results = new java.util.ArrayList<>();
        for (Future<String> future : futures) {
            results.add(future.get(30, TimeUnit.SECONDS));
        }
        pool.shutdown();
        assertThat(pool.awaitTermination(10, TimeUnit.SECONDS)).isTrue();

        assertThat(results).as("并发结果集 %s", results).filteredOn("OK"::equals).hasSize(1);
        // 落败者的拒绝码取决于时序：排在行锁前一刻订单仍是 PAID，走预留失败 BIL_REFUND_CONFLICT；
        // 胜者已完成全额退款把订单置 REFUNDED 后才拿到锁的，走状态校验 PARAM_INVALID。
        // 两者都是合法拒绝，断言只钉「有且只有一个成功 + 其余都是这两类业务拒绝」。
        assertThat(results)
                .as("并发结果集 %s", results)
                .filteredOn(code -> !"OK".equals(code))
                .hasSize(threads - 1)
                .allSatisfy(code -> assertThat(code).isIn("BIL_REFUND_CONFLICT", "PARAM_INVALID"));
        assertThat(channelCalls).hasValue(1);
        assertThat(jdbc.queryForObject(
                        "SELECT refund_cent FROM payment_order WHERE out_trade_no = ?", Long.class, order.outTradeNo()))
                .isEqualTo(1000L);
        assertThat(jdbc.queryForObject(
                        "SELECT refunding_cent FROM payment_order WHERE out_trade_no = ?",
                        Long.class,
                        order.outTradeNo()))
                .isZero();
        assertThat(jdbc.queryForObject(
                        "SELECT balance_after_cent FROM ledger_entry ORDER BY id DESC LIMIT 1", Long.class))
                .isZero();
        assertThat(jdbc.queryForObject(
                        "SELECT COUNT(1) FROM ledger_entry WHERE idempotency_key LIKE 'refund:%'", Integer.class))
                .isEqualTo(1);
    }

    /**
     * 全额退款完成后订单转 REFUNDED，再退同一单必须被状态校验挡住（PARAM_INVALID）。
     *
     * <p>并发用例里落败线程偶尔拿到这个码，本用例把它从「时序偶然」变成确定性覆盖：
     * 顺序执行，断言固定。</p>
     */
    @Test
    void secondRefundAfterFullRefundIsRejectedByStatus() {
        PaymentService.OrderView order = payment.createRecharge(1L, 1000L, "MOCK");
        payment.settleMockOrder(1L, order.outTradeNo());
        RefundService service = refundServiceWith(new MockPaymentGateway(""));

        service.refund(1L, order.outTradeNo(), 1000L, "全额退款", "operator", "full-1");
        assertThat(payment.find(1L, order.outTradeNo()).orElseThrow().status()).isEqualTo("REFUNDED");

        assertThatThrownBy(() -> service.refund(1L, order.outTradeNo(), 1000L, "重复退款", "operator", "full-2"))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("REFUNDED");
        assertThat(jdbc.queryForObject(
                        "SELECT refund_cent FROM payment_order WHERE out_trade_no = ?", Long.class, order.outTradeNo()))
                .isEqualTo(1000L);
    }

    private PaymentService newPaymentService(List<PaymentGateway> gateways) {
        RefundService refundService = new RefundService(new RefundTxService(jdbc, billing), gateways, jdbc);
        return new PaymentService(jdbc, billing, properties, gateways, refundService);
    }

    private RefundService refundServiceWith(PaymentGateway... gateways) {
        return new RefundService(new RefundTxService(jdbc, billing), List.of(gateways), jdbc);
    }

    private void insertRefund(
            String outTradeNo, String outRefundNo, long amountCent, String status, int attempts, String channel) {
        jdbc.update(
                "INSERT INTO payment_refund (tenant_id, out_trade_no, out_refund_no, channel, amount_cent, total_cent, "
                        + "status, attempts, local_done) VALUES (1, ?, ?, ?, ?, 1000, ?, ?, FALSE)",
                outTradeNo,
                outRefundNo,
                channel,
                amountCent,
                status,
                attempts);
        jdbc.update(
                "UPDATE payment_order SET refunding_cent = refunding_cent + ? WHERE out_trade_no = ?",
                amountCent,
                outTradeNo);
    }

    private void createSchema() {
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
                + "paid_cent BIGINT DEFAULT 0, refunding_cent BIGINT DEFAULT 0, status VARCHAR(16), issued_at TIMESTAMP NULL, paid_at TIMESTAMP NULL, "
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
                        + "refund_cent BIGINT DEFAULT 0, refunding_cent BIGINT DEFAULT 0, refunded_at TIMESTAMP NULL, "
                        + "late_paid BOOLEAN DEFAULT FALSE, "
                        + "created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP, updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP)");
        jdbc.execute("CREATE TABLE payment_refund (id BIGINT AUTO_INCREMENT PRIMARY KEY, tenant_id BIGINT, "
                + "out_trade_no VARCHAR(64), out_refund_no VARCHAR(64) UNIQUE, idempotency_key VARCHAR(128), "
                + "channel VARCHAR(16), amount_cent BIGINT, "
                + "total_cent BIGINT, reason VARCHAR(255), status VARCHAR(24), attempts INT DEFAULT 0, "
                + "next_retry_at TIMESTAMP NULL, last_attempt_at TIMESTAMP NULL, local_done BOOLEAN DEFAULT FALSE, "
                + "channel_refund_no VARCHAR(64), "
                + "operator VARCHAR(64), error_msg VARCHAR(255), created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP, "
                + "updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP, UNIQUE (tenant_id, idempotency_key))");
        jdbc.execute(
                "CREATE TABLE bill_refund (id BIGINT AUTO_INCREMENT PRIMARY KEY, tenant_id BIGINT, bill_id BIGINT, "
                        + "out_refund_no VARCHAR(64) UNIQUE, amount_cent BIGINT, status VARCHAR(16), applied_at TIMESTAMP NULL, "
                        + "created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP, updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP)");
        jdbc.execute("CREATE TABLE billing_reservation (id BIGINT AUTO_INCREMENT PRIMARY KEY, tenant_id BIGINT, "
                + "trace_id VARCHAR(64), kind VARCHAR(16) DEFAULT 'QUOTA', reserved_cent BIGINT, status VARCHAR(16), "
                + "expires_at TIMESTAMP, created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP, "
                + "updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP, UNIQUE (tenant_id, trace_id))");
        jdbc.execute("CREATE TABLE payment_notify_log (id BIGINT AUTO_INCREMENT PRIMARY KEY, channel VARCHAR(16), "
                + "out_trade_no VARCHAR(64), body CLOB, signature_ok BOOLEAN, processed BOOLEAN, error_msg VARCHAR(255), "
                + "created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP)");
    }
}
