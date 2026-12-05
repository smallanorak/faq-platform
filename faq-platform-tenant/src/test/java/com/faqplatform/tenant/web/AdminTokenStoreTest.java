package com.faqplatform.tenant.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/**
 * 令牌表化：种子写入、DB 为准、表不可用回落 yml、吊销不被配置复活。
 *
 * <p>DDL 与 V13 同构，只有 {@code CHAR(64)} 换成 {@code VARCHAR(64)}：
 * H2 的 CHAR 会补空格，会让「摘要是否相等」这类断言假失败。</p>
 */
class AdminTokenStoreTest {

    private static final String DDL = "CREATE TABLE admin_token ("
            + "id BIGINT AUTO_INCREMENT PRIMARY KEY, name VARCHAR(64) NOT NULL, "
            + "token_hash VARCHAR(64) NOT NULL, tenant_id BIGINT, "
            + "role VARCHAR(16) NOT NULL DEFAULT 'TENANT_ADMIN', enabled TINYINT NOT NULL DEFAULT 1, "
            + "remark VARCHAR(255), created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP, "
            + "updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP, deleted TINYINT NOT NULL DEFAULT 0)";

    private JdbcTemplate jdbc;
    private AdminProperties properties;
    private AdminTokenStore store;

    @BeforeEach
    void setUp() {
        DriverManagerDataSource dataSource =
                new DriverManagerDataSource("jdbc:h2:mem:admin_token;DB_CLOSE_DELAY=-1", "sa", "");
        jdbc = new JdbcTemplate(dataSource);
        jdbc.execute("DROP TABLE IF EXISTS admin_token");
        jdbc.execute(DDL);
        properties = new AdminProperties(
                true,
                "X-Admin-Token",
                List.of(new AdminProperties.AdminToken("local-admin-token", 1L, "TENANT_ADMIN", "local-admin")),
                true);
        // TTL=0 让每次 find 都重新读库，断言不受缓存干扰
        store = new AdminTokenStore(jdbc, properties, Duration.ZERO);
    }

    @Test
    @DisplayName("种子：启动后配置令牌进表，可按明文命中")
    void seedWritesConfiguredToken() {
        assertThat(store.seed()).isEqualTo(1);

        AdminProperties.AdminToken token = store.find("local-admin-token").orElseThrow();
        assertThat(token.tenantId()).isEqualTo(1L);
        assertThat(token.displayName()).isEqualTo("local-admin");
        assertThat(token.readonly()).isFalse();

        // 明文不落库：表里只有 64 位摘要
        String hash =
                jdbc.queryForObject("SELECT token_hash FROM admin_token WHERE name = 'local-admin'", String.class);
        assertThat(hash).hasSize(64).isNotEqualTo("local-admin-token");
        assertThat(hash).isEqualTo(AdminTokenStore.sha256("local-admin-token"));
    }

    @Test
    @DisplayName("种子幂等：同名记录已存在时不重复写入")
    void seedIsIdempotent() {
        assertThat(store.seed()).isEqualTo(1);
        assertThat(store.seed()).isZero();
        Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM admin_token", Integer.class);
        assertThat(count).isEqualTo(1);
    }

    @Test
    @DisplayName("停用后立即查不到（DB 为准，不再看 yml）")
    void disabledTokenIsRejected() {
        store.seed();
        jdbc.update("UPDATE admin_token SET enabled = 0 WHERE name = 'local-admin'");
        store.invalidate();

        assertThat(store.find("local-admin-token")).isEmpty();
    }

    @Test
    @DisplayName("吊销后不会被配置复活：表可用时表是唯一真相")
    void deletedTokenIsNotResurrected() {
        store.seed();
        jdbc.update("UPDATE admin_token SET deleted = 1 WHERE name = 'local-admin'");
        store.invalidate();

        assertThat(store.find("local-admin-token")).isEmpty();
    }

    @Test
    @DisplayName("表不可用时回落 yml，避免一次没跑迁移就把人锁在门外")
    void fallsBackToConfigWhenTableUnavailable() {
        jdbc.execute("DROP TABLE admin_token");

        AdminProperties.AdminToken token = store.find("local-admin-token").orElseThrow();
        assertThat(token.tenantId()).isEqualTo(1L);
        assertThat(store.usingDatabase()).isFalse();
    }

    @Test
    @DisplayName("误删后靠重启恢复：同名软删行被种子里新启用")
    void seedRevivesDeletedRow() {
        store.seed();
        jdbc.update("UPDATE admin_token SET deleted = 1 WHERE name = 'local-admin'");
        store.invalidate();
        assertThat(store.find("local-admin-token")).isEmpty();

        assertThat(store.seed()).isEqualTo(1);
        assertThat(store.find("local-admin-token")).isPresent();
        Integer live = jdbc.queryForObject(
                "SELECT COUNT(*) FROM admin_token WHERE name = 'local-admin' AND deleted = 0", Integer.class);
        assertThat(live).isEqualTo(1);
    }

    @Test
    @DisplayName("摘要：SHA-256 十六进制小写，已知向量一致")
    void sha256MatchesKnownVector() {
        assertThat(AdminTokenStore.sha256("abc"))
                .isEqualTo("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
    }
}
