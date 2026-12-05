package com.faqplatform.tenant.registry;

import com.faqplatform.core.exception.BizException;
import com.faqplatform.core.exception.ErrorCode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 租户提示词存储：读写、清除、长度校验与缓存失效。
 * <p>用 H2 跑真实 SQL：列名写错、缓存没清这些错误必须在这里暴露。</p>
 */
class JdbcSystemPromptStoreTest {

    private static final String DDL = "CREATE TABLE tenant ("
            + "id BIGINT PRIMARY KEY, llm_system_prompt VARCHAR(1000), deleted TINYINT DEFAULT 0)";

    private JdbcTemplate jdbc;
    private JdbcSystemPromptStore store;

    @BeforeEach
    void setUp() {
        DriverManagerDataSource dataSource = new DriverManagerDataSource(
                "jdbc:h2:mem:prompt_store;DB_CLOSE_DELAY=-1", "sa", "");
        jdbc = new JdbcTemplate(dataSource);
        jdbc.execute("DROP TABLE IF EXISTS tenant");
        jdbc.execute(DDL);
        jdbc.update("INSERT INTO tenant (id, llm_system_prompt, deleted) VALUES (1, NULL, 0)");
        store = new JdbcSystemPromptStore(jdbc, Duration.ofSeconds(60));
    }

    @Test
    @DisplayName("未配置返回 null")
    void missingPromptIsNull() {
        assertThat(store.promptFor(1L)).isNull();
    }

    @Test
    @DisplayName("保存后立即可读，缓存同步失效")
    void saveIsVisibleImmediately() {
        jdbc.update("UPDATE tenant SET llm_system_prompt = ? WHERE id = 1", "旧提示词");
        assertThat(store.promptFor(1L)).isEqualTo("旧提示词");

        store.save(1L, "新提示词");

        assertThat(store.promptFor(1L)).isEqualTo("新提示词");
    }

    @Test
    @DisplayName("空白按清除处理")
    void blankClearsPrompt() {
        store.save(1L, "先写一条");
        store.save(1L, "   ");

        assertThat(store.promptFor(1L)).isNull();
    }

    @Test
    @DisplayName("超过 1000 字拒绝写入")
    void tooLongIsRejected() {
        assertThatThrownBy(() -> store.save(1L, "字".repeat(1001)))
                .isInstanceOf(BizException.class)
                .extracting(ex -> ((BizException) ex).errorCode())
                .isEqualTo(ErrorCode.PARAM_INVALID);
    }

    @Test
    @DisplayName("租户不存在或已删除：NOT_FOUND")
    void missingTenantIsRejected() {
        assertThatThrownBy(() -> store.save(2L, "提示词"))
                .isInstanceOf(BizException.class)
                .extracting(ex -> ((BizException) ex).errorCode())
                .isEqualTo(ErrorCode.NOT_FOUND);
    }
}
