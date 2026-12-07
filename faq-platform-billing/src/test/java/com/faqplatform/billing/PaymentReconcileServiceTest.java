package com.faqplatform.billing;

import static org.assertj.core.api.Assertions.assertThat;

import com.faqplatform.billing.service.PaymentReconcileService;
import com.faqplatform.core.spi.PaymentGateway;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

class PaymentReconcileServiceTest {

    private JdbcTemplate jdbc;

    private PaymentReconcileService service;

    @BeforeEach
    void setUp() {
        DriverManagerDataSource ds = new DriverManagerDataSource(
                "jdbc:h2:mem:reconcile" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
        jdbc = new JdbcTemplate(ds);
        jdbc.execute("CREATE TABLE payment_order (id BIGINT AUTO_INCREMENT PRIMARY KEY, tenant_id BIGINT, "
                + "out_trade_no VARCHAR(64), channel VARCHAR(16), amount_cent BIGINT, status VARCHAR(16), "
                + "created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP)");
        jdbc.execute("CREATE TABLE payment_reconcile_diff (id BIGINT AUTO_INCREMENT PRIMARY KEY, biz_date DATE, "
                + "channel VARCHAR(16), out_trade_no VARCHAR(64), diff_type VARCHAR(32), local_status VARCHAR(16), "
                + "channel_status VARCHAR(16), expected_cent BIGINT, actual_cent BIGINT, detail VARCHAR(500), "
                + "status VARCHAR(16) DEFAULT 'OPEN', resolved_by VARCHAR(64), resolved_note VARCHAR(255), "
                + "resolved_at TIMESTAMP NULL, created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP, "
                + "updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP, UNIQUE (biz_date, out_trade_no, diff_type))");
        jdbc.execute("CREATE TABLE payment_refund (id BIGINT AUTO_INCREMENT PRIMARY KEY, tenant_id BIGINT, "
                + "out_trade_no VARCHAR(64), out_refund_no VARCHAR(64), channel VARCHAR(16), amount_cent BIGINT, "
                + "status VARCHAR(24), created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP)");
        PaymentGateway gateway = new PaymentGateway() {
            @Override
            public String channel() {
                return "WECHAT";
            }

            @Override
            public CreateResult create(CreateRequest request) {
                return new CreateResult("url", "c1");
            }

            @Override
            public QueryResult query(String outTradeNo) {
                if ("P-LOCAL-PAID".equals(outTradeNo)) {
                    return new QueryResult("PENDING", null, 1000L, "未支付");
                }
                if ("P-LOCAL-PENDING".equals(outTradeNo)) {
                    return new QueryResult("PAID", "c2", 2000L, "已支付");
                }
                return new QueryResult("PAID", "c3", 500L, "金额不一致");
            }

            @Override
            public NotifyResult verifyNotify(Map<String, String> headers, String body) {
                return new NotifyResult(false, false, null, null, 0L, "unused");
            }
        };
        service = new PaymentReconcileService(jdbc, List.of(gateway));
    }

    @Test
    void writesThreeKindsOfDifferencesAndResolves() {
        jdbc.update("INSERT INTO payment_order (tenant_id, out_trade_no, channel, amount_cent, status) "
                + "VALUES (1, 'P-LOCAL-PAID', 'WECHAT', 1000, 'PAID'), "
                + "(1, 'P-LOCAL-PENDING', 'WECHAT', 2000, 'PENDING'), "
                + "(1, 'P-AMOUNT', 'WECHAT', 600, 'PAID')");

        PaymentReconcileService.ReconcileSummary summary = service.reconcile(LocalDate.now(), LocalDate.now(), 100);

        assertThat(summary.scanned()).isEqualTo(3);
        assertThat(summary.created()).isEqualTo(3);
        assertThat(summary.open()).isEqualTo(3);
        assertThat(service.diffs("OPEN", 10))
                .extracting(PaymentReconcileService.DiffView::diffType)
                .containsExactlyInAnyOrder("LOCAL_PAID_CHANNEL_UNPAID", "LOCAL_UNPAID_CHANNEL_PAID", "AMOUNT_MISMATCH");

        long id = service.diffs("OPEN", 10).get(0).id();
        service.resolve(id, "RESOLVED", "ops", "已核对");
        assertThat(service.diffs("OPEN", 10)).hasSize(2);
    }

    @Test
    void recordsRefundThatChannelSucceededButLocalDidNotApply() {
        jdbc.update("INSERT INTO payment_refund (tenant_id, out_trade_no, out_refund_no, channel, amount_cent, status) "
                + "VALUES (1, 'P-1', 'R-1', 'WECHAT', 400, 'CHANNEL_SUCCESS')");

        PaymentReconcileService.ReconcileSummary summary = service.reconcile(LocalDate.now(), LocalDate.now(), 100);

        assertThat(summary.created()).isEqualTo(1);
        assertThat(service.diffs("OPEN", 10)).singleElement().satisfies(diff -> {
            assertThat(diff.diffType()).isEqualTo("REFUND_LOCAL_PENDING");
            assertThat(diff.outTradeNo()).isEqualTo("R-1");
            assertThat(diff.expectedCent()).isEqualTo(400L);
        });
    }
}
