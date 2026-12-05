package com.faqplatform.statistic;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/**
 * 平台端跨租户用量：调用量与命中率按租户聚合，没有调用的租户也要有行。
 */
class PlatformUsageQueryTest {

    private static final String DDL_TENANT = "CREATE TABLE tenant (id BIGINT PRIMARY KEY, "
            + "code VARCHAR(32), name VARCHAR(64), status VARCHAR(16), deleted TINYINT DEFAULT 0)";
    private static final String DDL_CALL = "CREATE TABLE qa_call_log (id BIGINT AUTO_INCREMENT PRIMARY KEY, "
            + "tenant_id BIGINT, source VARCHAR(16), cost_ms INT, prompt_tokens INT, completion_tokens INT, "
            + "created_at TIMESTAMP)";
    private static final String DDL_FAQ = "CREATE TABLE faq_item (id BIGINT AUTO_INCREMENT PRIMARY KEY, "
            + "tenant_id BIGINT, deleted TINYINT DEFAULT 0)";

    private JdbcTemplate jdbc;
    private PlatformUsageQuery query;

    @BeforeEach
    void setUp() {
        DriverManagerDataSource dataSource =
                new DriverManagerDataSource("jdbc:h2:mem:platform_usage;DB_CLOSE_DELAY=-1", "sa", "");
        jdbc = new JdbcTemplate(dataSource);
        jdbc.execute("DROP TABLE IF EXISTS tenant");
        jdbc.execute("DROP TABLE IF EXISTS qa_call_log");
        jdbc.execute("DROP TABLE IF EXISTS faq_item");
        jdbc.execute(DDL_TENANT);
        jdbc.execute(DDL_CALL);
        jdbc.execute(DDL_FAQ);
        jdbc.update("INSERT INTO tenant (id, code, name, status, deleted) VALUES (1, 'acme', 'Acme', 'ENABLED', 0)");
        jdbc.update("INSERT INTO tenant (id, code, name, status, deleted) VALUES (2, 'idle', 'Idle', 'ENABLED', 0)");
        jdbc.update("INSERT INTO tenant (id, code, name, status, deleted) VALUES (3, 'gone', 'Gone', 'ENABLED', 1)");
        jdbc.update("INSERT INTO faq_item (tenant_id, deleted) VALUES (1, 0)");
        jdbc.update("INSERT INTO faq_item (tenant_id, deleted) VALUES (1, 0)");
        jdbc.update("INSERT INTO faq_item (tenant_id, deleted) VALUES (1, 1)");
        query = new PlatformUsageQuery(jdbc);
    }

    private void call(long tenantId, String source, int costMs, LocalDateTime at) {
        jdbc.update(
                "INSERT INTO qa_call_log (tenant_id, source, cost_ms, created_at) VALUES (?, ?, ?, ?)",
                tenantId,
                source,
                costMs,
                Timestamp.valueOf(at));
    }

    private void generatedCall(long tenantId, int costMs, int promptTokens, int completionTokens) {
        jdbc.update(
                "INSERT INTO qa_call_log (tenant_id, source, cost_ms, prompt_tokens, completion_tokens, created_at) "
                        + "VALUES (?, 'GENERATED', ?, ?, ?, ?)",
                tenantId,
                costMs,
                promptTokens,
                completionTokens,
                Timestamp.valueOf(LocalDateTime.now().minusMinutes(1)));
    }

    @Test
    @DisplayName("按租户聚合调用量、命中率与 FAQ 存量；闲置租户返回 0 行数据而不是缺失")
    void aggregatesPerTenant() {
        LocalDateTime now = LocalDateTime.now();
        call(1, "FAQ", 10, now.minusHours(1));
        call(1, "FAQ", 30, now.minusHours(2));
        call(1, "FALLBACK", 50, now.minusHours(3));

        PlatformUsageQuery.Report report = query.report(7);

        assertThat(report.days()).isEqualTo(7);
        assertThat(report.tenants())
                .extracting(PlatformUsageQuery.TenantUsage::code)
                .containsExactly("acme", "idle");

        PlatformUsageQuery.TenantUsage acme = report.tenants().get(0);
        assertThat(acme.total()).isEqualTo(3);
        assertThat(acme.faqHits()).isEqualTo(2);
        assertThat(acme.fallbacks()).isEqualTo(1);
        assertThat(acme.generated()).isZero();
        assertThat(acme.faqCount()).isEqualTo(2);
        assertThat(acme.hitRate()).isEqualTo(0.6667);
        assertThat(acme.avgCostMs()).isEqualTo(30.0);

        PlatformUsageQuery.TenantUsage idle = report.tenants().get(1);
        assertThat(idle.total()).isZero();
        assertThat(idle.hitRate()).isZero();
        assertThat(idle.avgCostMs()).isZero();
        assertThat(idle.promptTokens()).isZero();
    }

    @Test
    @DisplayName("生成次数与 token 用量按租户汇总，未生成时为 0")
    void sumsGeneratedTokens() {
        generatedCall(1, 800, 420, 90);
        generatedCall(1, 1200, 380, 110);

        PlatformUsageQuery.TenantUsage acme = query.report(7).tenants().get(0);

        assertThat(acme.generated()).isEqualTo(2);
        assertThat(acme.promptTokens()).isEqualTo(800);
        assertThat(acme.completionTokens()).isEqualTo(200);
        assertThat(acme.hitRate()).isZero();
    }

    @Test
    @DisplayName("被安全策略拒绝的请求不计入命中率分母")
    void rejectedRequestsDoNotDiluteHitRate() {
        LocalDateTime now = LocalDateTime.now();
        call(1, "FAQ", 10, now.minusHours(1));
        call(1, "REJECTED", 5, now.minusHours(1));

        PlatformUsageQuery.TenantUsage acme = query.report(1).tenants().get(0);

        assertThat(acme.total()).isEqualTo(2);
        assertThat(acme.rejected()).isEqualTo(1);
        assertThat(acme.hitRate()).isEqualTo(1.0);
    }

    @Test
    @DisplayName("窗口外的调用不计入")
    void excludesCallsOutsideWindow() {
        call(1, "FAQ", 10, LocalDateTime.now().minusDays(10));

        PlatformUsageQuery.TenantUsage acme = query.report(7).tenants().get(0);

        assertThat(acme.total()).isZero();
    }

    @Test
    @DisplayName("days 越界被裁剪到合法范围，不抛异常")
    void clampsDays() {
        List<PlatformUsageQuery.TenantUsage> zero = query.report(0).tenants();
        assertThat(query.report(0).days()).isEqualTo(1);
        assertThat(zero).hasSize(2);
    }
}
