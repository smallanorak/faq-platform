package com.faqplatform.billing;

import static org.assertj.core.api.Assertions.assertThat;

import com.faqplatform.billing.service.BillingNoticeService;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

class BillingNoticeServiceTest {

    private JdbcTemplate jdbc;

    private BillingNoticeService service;

    @BeforeEach
    void setUp() {
        DriverManagerDataSource ds = new DriverManagerDataSource(
                "jdbc:h2:mem:notice" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
        jdbc = new JdbcTemplate(ds);
        jdbc.execute("CREATE TABLE tenant (id BIGINT PRIMARY KEY, plan_code VARCHAR(32), status VARCHAR(16), "
                + "expire_at TIMESTAMP NULL, deleted TINYINT DEFAULT 0)");
        jdbc.execute("CREATE TABLE subscription (id BIGINT AUTO_INCREMENT PRIMARY KEY, tenant_id BIGINT, "
                + "plan_code VARCHAR(32), status VARCHAR(16), auto_renew BOOLEAN, cancel_at_period_end BOOLEAN, "
                + "end_at TIMESTAMP NULL, deleted TINYINT DEFAULT 0)");
        jdbc.execute("CREATE TABLE bill (id BIGINT AUTO_INCREMENT PRIMARY KEY, tenant_id BIGINT, period CHAR(7), "
                + "amount_cent BIGINT, paid_cent BIGINT, status VARCHAR(16), issued_at TIMESTAMP NULL)");
        jdbc.execute("CREATE TABLE payment_order (id BIGINT AUTO_INCREMENT PRIMARY KEY, tenant_id BIGINT, "
                + "out_trade_no VARCHAR(64), status VARCHAR(16), created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP)");
        jdbc.execute("CREATE TABLE billing_notice (id BIGINT AUTO_INCREMENT PRIMARY KEY, tenant_id BIGINT, "
                + "notice_type VARCHAR(32), level VARCHAR(8), title VARCHAR(128), content VARCHAR(500), "
                + "ref_type VARCHAR(32), ref_id VARCHAR(64), dedup_key VARCHAR(128) UNIQUE, status VARCHAR(16) DEFAULT 'UNREAD', "
                + "read_at TIMESTAMP NULL, created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP)");
        service = new BillingNoticeService(jdbc);
        jdbc.update(
                "INSERT INTO tenant (id, plan_code, status, expire_at) VALUES (7, 'BASIC', 'ENABLED', ?)",
                Timestamp.valueOf(LocalDateTime.now().minusDays(1)));
        jdbc.update(
                "INSERT INTO subscription (tenant_id, plan_code, status, auto_renew, cancel_at_period_end, end_at) "
                        + "VALUES (7, 'BASIC', 'ACTIVE', FALSE, FALSE, ?)",
                Timestamp.valueOf(LocalDateTime.now().plusDays(3)));
        jdbc.update(
                "INSERT INTO bill (tenant_id, period, amount_cent, paid_cent, status, issued_at) "
                        + "VALUES (7, '2026-10', 1000, 200, 'PARTIAL', ?)",
                Timestamp.valueOf(LocalDateTime.now().minusDays(10)));
        jdbc.update("INSERT INTO payment_order (tenant_id, out_trade_no, status) VALUES (7, 'P-FAIL', 'FAILED')");
    }

    @Test
    void scanCreatesDedupedNoticesAndMarksRead() {
        assertThat(service.scan()).isEqualTo(4);
        assertThat(service.scan()).isZero();
        assertThat(service.list(7, true, 10)).hasSize(4);
        assertThat(service.list(7, true, 10))
                .extracting(BillingNoticeService.NoticeView::noticeType)
                .containsExactlyInAnyOrder(
                        "SUBSCRIPTION_EXPIRING", "SUBSCRIPTION_PAST_DUE", "BILL_OVERDUE", "PAYMENT_FAILED");

        long id = service.list(7, true, 10).get(0).id();
        assertThat(service.markRead(7, id)).isTrue();
        assertThat(service.list(7, true, 10)).hasSize(3);
    }
}
