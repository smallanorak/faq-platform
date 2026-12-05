package com.faqplatform.tenant.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.faqplatform.core.exception.BizException;
import com.faqplatform.core.exception.ErrorCode;
import com.faqplatform.tenant.registry.JdbcTenantRegistry;
import com.faqplatform.tenant.service.TenantAdminService.TenantRow;
import java.time.Duration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/**
 * 平台端租户治理：校验前置、重复编码、配额变更后的缓存失效。
 */
class TenantAdminServiceTest {

    /** 与 V1 迁移保持同构：code 上有唯一键，否则「重复编码」用例会假通过。 */
    private static final String DDL = "CREATE TABLE tenant ("
            + "id BIGINT PRIMARY KEY, code VARCHAR(64) NOT NULL UNIQUE, name VARCHAR(128) NOT NULL, "
            + "isolation VARCHAR(16) DEFAULT 'ROW', status VARCHAR(16) DEFAULT 'ENABLED', "
            + "max_faq INT DEFAULT 5000, max_qps INT DEFAULT 20, daily_token_limit BIGINT DEFAULT 0, "
            + "expire_at TIMESTAMP, deleted TINYINT DEFAULT 0)";

    private JdbcTemplate jdbc;
    private JdbcTenantRegistry registry;
    private TenantAdminService service;

    @BeforeEach
    void setUp() {
        DriverManagerDataSource dataSource =
                new DriverManagerDataSource("jdbc:h2:mem:tenant_admin;DB_CLOSE_DELAY=-1", "sa", "");
        jdbc = new JdbcTemplate(dataSource);
        jdbc.execute("DROP TABLE IF EXISTS tenant");
        jdbc.execute(DDL);
        registry = new JdbcTenantRegistry(jdbc, Duration.ofSeconds(60));
        service = new TenantAdminService(jdbc, registry);
    }

    @Test
    @DisplayName("开通租户：落库并回读，初始为 ENABLED")
    void createsTenantAndReadsBack() {
        TenantRow row = service.create("acme", "Acme 公司", 3000, 50, 100000);

        assertThat(row.id()).isNotNull();
        assertThat(row.code()).isEqualTo("acme");
        assertThat(row.name()).isEqualTo("Acme 公司");
        assertThat(row.status()).isEqualTo("ENABLED");
        assertThat(row.maxFaq()).isEqualTo(3000);
        assertThat(row.maxQps()).isEqualTo(50);
        assertThat(row.dailyTokenLimit()).isEqualTo(100000);

        Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM tenant WHERE code = 'acme'", Integer.class);
        assertThat(count).isEqualTo(1);
    }

    @Test
    @DisplayName("开通租户：空编码 / 空名称 / 非正配额全部拒绝")
    void rejectsInvalidCreateInput() {
        assertThatThrownBy(() -> service.create(" ", "名称", 100, 10, 0))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("code");
        assertThatThrownBy(() -> service.create("code", "", 100, 10, 0))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("name");
        assertThatThrownBy(() -> service.create("code", "名称", 0, 10, 0))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("maxFaq");
        assertThatThrownBy(() -> service.create("code", "名称", 100, 0, 0))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("maxFaq");
        assertThatThrownBy(() -> service.create("code", "名称", 100, 10, -1))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("dailyTokenLimit");
    }

    @Test
    @DisplayName("开通租户：编码重复转成业务异常，不暴露 SQL 细节")
    void rejectsDuplicateCode() {
        service.create("dup", "第一个", 100, 10, 0);

        assertThatThrownBy(() -> service.create("dup", "第二个", 100, 10, 0))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("租户编码已存在");
    }

    @Test
    @DisplayName("改配额：写库成功并立即失效本地缓存")
    void updatesQuotaAndInvalidatesCache() {
        TenantRow row = service.create("q", "配额租户", 100, 10, 0);
        assertThat(registry.requireActive(row.id()).maxQps()).isEqualTo(10);

        TenantRow updated = service.updateQuota(row.id(), 200, 40, 100000);

        assertThat(updated.maxFaq()).isEqualTo(200);
        assertThat(updated.maxQps()).isEqualTo(40);
        assertThat(updated.dailyTokenLimit()).isEqualTo(100000);
        assertThat(registry.requireActive(row.id()).maxQps())
                .as("治理接口改完必须立刻生效，不能等 60 秒 TTL")
                .isEqualTo(40);
    }

    @Test
    @DisplayName("改配额：租户不存在 / 配额非正数都拒绝")
    void rejectsInvalidQuotaUpdate() {
        assertThatThrownBy(() -> service.updateQuota(404L, 100, 10, 0))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("租户不存在");
        assertThatThrownBy(() -> service.updateQuota(404L, -1, 10, 0))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("maxFaq");
    }

    @Test
    @DisplayName("停用租户：库里状态变更，租户守卫立刻拦截")
    void disablesTenantAndGuardsImmediately() {
        TenantRow row = service.create("off", "待停用", 100, 10, 0);
        assertThat(registry.requireActive(row.id()).code()).isEqualTo("off");

        TenantRow disabled = service.updateStatus(row.id(), false);

        assertThat(disabled.status()).isEqualTo("DISABLED");
        assertThatThrownBy(() -> registry.requireActive(row.id()))
                .isInstanceOf(BizException.class)
                .extracting(ex -> ((BizException) ex).errorCode())
                .isEqualTo(ErrorCode.TENANT_DISABLED);
    }

    @Test
    @DisplayName("启停：租户不存在时拒绝")
    void rejectsStatusUpdateForMissingTenant() {
        assertThatThrownBy(() -> service.updateStatus(404L, true))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("租户不存在");
    }

    @Test
    @DisplayName("列表：不返回软删租户")
    void listsOnlyLiveTenants() {
        service.create("a", "甲", 100, 10, 0);
        service.create("b", "乙", 100, 10, 0);
        jdbc.update("UPDATE tenant SET deleted = 1 WHERE code = 'b'");

        assertThat(service.list()).extracting(TenantRow::code).containsExactly("a");
    }
}
