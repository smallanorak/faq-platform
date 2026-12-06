package com.faqplatform.tenant.registry;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.faqplatform.core.exception.BizException;
import com.faqplatform.core.exception.ErrorCode;
import com.faqplatform.core.tenant.TenantGuard.TenantPolicy;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/**
 * 租户注册表：状态机、过期判断、缓存窗口与失效、查库失败不缓存。
 * <p>用 H2 跑真实 SQL，避免 mock 出来的「假通过」——SQL 字段名改错时这里必须红。</p>
 */
class JdbcTenantRegistryTest {

    private static final String DDL = "CREATE TABLE tenant ("
            + "id BIGINT PRIMARY KEY, code VARCHAR(64), name VARCHAR(128), isolation VARCHAR(16), "
            + "status VARCHAR(16), max_faq INT, max_qps INT, expire_at TIMESTAMP, deleted TINYINT DEFAULT 0)";

    private JdbcTemplate jdbc;
    private JdbcTenantRegistry registry;

    @BeforeEach
    void setUp() {
        DriverManagerDataSource dataSource =
                new DriverManagerDataSource("jdbc:h2:mem:tenant_registry;DB_CLOSE_DELAY=-1", "sa", "");
        jdbc = new JdbcTemplate(dataSource);
        jdbc.execute("DROP TABLE IF EXISTS tenant");
        jdbc.execute(DDL);
        registry = new JdbcTenantRegistry(jdbc, Duration.ofSeconds(60));
    }

    @Test
    @DisplayName("ENABLED 且未过期：返回配额")
    void returnsPolicyForActiveTenant() {
        insert(1L, "ENABLED", 5000, 20, null, 0);

        TenantPolicy policy = registry.requireActive(1L);

        assertThat(policy.tenantId()).isEqualTo(1L);
        assertThat(policy.code()).isEqualTo("t1");
        assertThat(policy.maxFaq()).isEqualTo(5000);
        assertThat(policy.maxQps()).isEqualTo(20);
    }

    @Test
    @DisplayName("租户 ID 为空：TENANT_MISSING")
    void rejectsNullTenantId() {
        assertThatThrownBy(() -> registry.requireActive(null))
                .isInstanceOf(BizException.class)
                .extracting(ex -> ((BizException) ex).errorCode())
                .isEqualTo(ErrorCode.TENANT_MISSING);
    }

    @Test
    @DisplayName("不存在或已软删：TENANT_MISSING")
    void rejectsMissingTenant() {
        insert(2L, "ENABLED", 100, 10, null, 1);

        assertThatThrownBy(() -> registry.requireActive(404L))
                .isInstanceOf(BizException.class)
                .extracting(ex -> ((BizException) ex).errorCode())
                .isEqualTo(ErrorCode.TENANT_MISSING);
        assertThatThrownBy(() -> registry.requireActive(2L))
                .isInstanceOf(BizException.class)
                .extracting(ex -> ((BizException) ex).errorCode())
                .isEqualTo(ErrorCode.TENANT_MISSING);
    }

    @Test
    @DisplayName("状态非 ENABLED：TENANT_DISABLED")
    void rejectsDisabledTenant() {
        insert(3L, "DISABLED", 100, 10, null, 0);

        assertThatThrownBy(() -> registry.requireActive(3L))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("禁用")
                .extracting(ex -> ((BizException) ex).errorCode())
                .isEqualTo(ErrorCode.TENANT_DISABLED);
    }

    @Test
    @DisplayName("已过 expire_at：TENANT_DISABLED 且提示已过期")
    void rejectsExpiredTenant() {
        insert(4L, "ENABLED", 100, 10, Timestamp.from(Instant.now().minusSeconds(60)), 0);

        assertThatThrownBy(() -> registry.requireActive(4L))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("已过期");
    }

    @Test
    @DisplayName("宽限期内仍放行，超过宽限才拒绝")
    void allowsWithinGracePeriod() {
        JdbcTenantRegistry withGrace =
                new JdbcTenantRegistry(jdbc, Duration.ofSeconds(60), Duration.ofDays(3));
        insert(7L, "ENABLED", 100, 10, Timestamp.from(Instant.now().minusSeconds(3600)), 0);

        assertThat(withGrace.requireActive(7L).tenantId()).isEqualTo(7L);

        withGrace.invalidate(7L);
        jdbc.update(
                "UPDATE tenant SET expire_at = ? WHERE id = 7",
                Timestamp.from(Instant.now().minus(Duration.ofDays(4))));
        assertThatThrownBy(() -> withGrace.requireActive(7L))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("已过期");
    }

    @Test
    @DisplayName("TTL 内走缓存，invalidate 后立即读到新值")
    void cachesUntilInvalidated() {
        insert(5L, "ENABLED", 100, 10, null, 0);
        assertThat(registry.requireActive(5L).maxQps()).isEqualTo(10);

        jdbc.update("UPDATE tenant SET max_qps = 99 WHERE id = 5");
        assertThat(registry.requireActive(5L).maxQps()).as("缓存窗口内仍是旧值").isEqualTo(10);

        registry.invalidate(5L);
        assertThat(registry.requireActive(5L).maxQps()).as("失效后读到新值").isEqualTo(99);
    }

    @Test
    @DisplayName("查库失败不缓存，恢复后能正常读取")
    void doesNotCacheLookupFailure() {
        insert(6L, "ENABLED", 100, 10, null, 0);
        jdbc.execute("DROP TABLE tenant");

        assertThatThrownBy(() -> registry.requireActive(6L))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("不可用");

        jdbc.execute(DDL);
        insert(6L, "ENABLED", 200, 30, null, 0);

        assertThat(registry.requireActive(6L).maxQps()).as("失败结果不应被固化").isEqualTo(30);
    }

    private void insert(Long id, String status, int maxFaq, int maxQps, Timestamp expireAt, int deleted) {
        jdbc.update(
                "INSERT INTO tenant (id, code, name, isolation, status, max_faq, max_qps, expire_at, deleted) "
                        + "VALUES (?, ?, ?, 'ROW', ?, ?, ?, ?, ?)",
                id,
                "t" + id,
                "租户" + id,
                status,
                maxFaq,
                maxQps,
                expireAt,
                deleted);
    }
}
