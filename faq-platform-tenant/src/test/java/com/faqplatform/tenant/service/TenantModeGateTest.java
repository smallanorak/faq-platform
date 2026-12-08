package com.faqplatform.tenant.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/**
 * 接入模式闸门：FAQ 关生成，BOT/BOTH 放行，改完立即失效。
 */
class TenantModeGateTest {

    private JdbcTemplate jdbc;
    private TenantModeGate gate;

    @BeforeEach
    void setUp() {
        DriverManagerDataSource dataSource =
                new DriverManagerDataSource("jdbc:h2:mem:tenant_mode;DB_CLOSE_DELAY=-1", "sa", "");
        jdbc = new JdbcTemplate(dataSource);
        jdbc.execute("DROP TABLE IF EXISTS tenant");
        jdbc.execute("CREATE TABLE tenant (id BIGINT PRIMARY KEY, mode VARCHAR(8), deleted TINYINT DEFAULT 0)");
        jdbc.update("INSERT INTO tenant (id, mode, deleted) VALUES (1, 'FAQ', 0)");
        jdbc.update("INSERT INTO tenant (id, mode, deleted) VALUES (2, 'BOT', 0)");
        jdbc.update("INSERT INTO tenant (id, mode, deleted) VALUES (3, 'BOTH', 0)");
        jdbc.update("INSERT INTO tenant (id, mode, deleted) VALUES (4, 'FAQ', 1)");
        gate = new TenantModeGate(jdbc, Duration.ofMinutes(5));
    }

    @Test
    @DisplayName("FAQ 模式不允许生成，BOT/BOTH 放行")
    void onlyFaqBlocksGeneration() {
        assertThat(gate.allowGeneration(1L)).isFalse();
        assertThat(gate.allowGeneration(2L)).isTrue();
        assertThat(gate.allowGeneration(3L)).isTrue();
    }

    @Test
    @DisplayName("租户不存在或已软删时不阻断生成")
    void missingTenantFailsOpen() {
        assertThat(gate.allowGeneration(4L)).isTrue();
        assertThat(gate.allowGeneration(99L)).isTrue();
        assertThat(gate.allowGeneration(null)).isTrue();
    }

    @Test
    @DisplayName("缓存生效，invalidate 后立即读到新模式")
    void invalidateRefreshesCache() {
        assertThat(gate.modeOf(1L)).isEqualTo("FAQ");

        jdbc.update("UPDATE tenant SET mode = 'BOTH' WHERE id = 1");
        assertThat(gate.allowGeneration(1L)).isFalse();

        gate.invalidate(1L);
        assertThat(gate.modeOf(1L)).isEqualTo("BOTH");
        assertThat(gate.allowGeneration(1L)).isTrue();
    }

    @Test
    @DisplayName("库不可用时按放行处理，不把问答打成兜底")
    void queryFailureAllowsGeneration() {
        jdbc.execute("DROP TABLE tenant");

        assertThat(gate.allowGeneration(1L)).isTrue();
    }

    @Test
    @DisplayName("额度不足时即便模式允许也降级；FAQ 模式不再查额度")
    void quotaGateCanBlockGeneration() {
        TenantModeGate quotaAware = new TenantModeGate(jdbc, Duration.ofMinutes(5), tenantId -> false);

        assertThat(quotaAware.allowGeneration(2L)).isFalse();
        assertThat(quotaAware.allowGeneration(1L)).isFalse();
    }

    @Test
    @DisplayName("FAQ 模式下配了自有模型也允许生成，但仍受额度约束")
    void customModelUnlocksFaqMode() {
        TenantModeGate withModel = new TenantModeGate(
                jdbc,
                Duration.ofMinutes(5),
                tenantId -> true,
                tenantId -> tenantId != null && tenantId == 1L
                        ? java.util.Optional.of(new com.faqplatform.core.spi.TenantLlmConfigStore.LlmOverride(
                                "http://127.0.0.1:9099/v1", "m", "sk"))
                        : java.util.Optional.empty());

        assertThat(withModel.allowGeneration(1L)).isTrue();
        assertThat(withModel.allowGeneration(2L)).isTrue();

        TenantModeGate quotaBlocked = new TenantModeGate(
                jdbc,
                Duration.ofMinutes(5),
                tenantId -> false,
                tenantId -> java.util.Optional.of(new com.faqplatform.core.spi.TenantLlmConfigStore.LlmOverride(
                        "http://127.0.0.1:9099/v1", "m", "sk")));
        assertThat(quotaBlocked.allowGeneration(1L)).isFalse();
    }

    @Test
    @DisplayName("额度闸门抛异常时放行，避免计费库故障扩面")
    void quotaFailureFailsOpen() {
        TenantModeGate quotaAware = new TenantModeGate(jdbc, Duration.ofMinutes(5), tenantId -> {
            throw new IllegalStateException("billing down");
        });

        assertThat(quotaAware.allowGeneration(3L)).isTrue();
    }
}
