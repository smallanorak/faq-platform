package com.faqplatform.statistic;

import static org.assertj.core.api.Assertions.assertThat;

import com.faqplatform.core.spi.TokenQuotaGuard;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/**
 * 租户生成 token 配额：额度读 tenant，当日已用按 qa_call_log 的 prompt + completion 合计。
 */
class JdbcTokenQuotaGuardTest {

    private static final String DDL_TENANT = "CREATE TABLE tenant (id BIGINT PRIMARY KEY, "
            + "code VARCHAR(32), name VARCHAR(64), status VARCHAR(16), "
            + "daily_token_limit BIGINT DEFAULT 0, deleted TINYINT DEFAULT 0)";
    private static final String DDL_CALL = "CREATE TABLE qa_call_log (id BIGINT AUTO_INCREMENT PRIMARY KEY, "
            + "tenant_id BIGINT, source VARCHAR(16), prompt_tokens INT, completion_tokens INT, "
            + "created_at TIMESTAMP)";

    private JdbcTemplate jdbc;
    private JdbcTokenQuotaGuard guard;

    @BeforeEach
    void setUp() {
        DriverManagerDataSource dataSource =
                new DriverManagerDataSource("jdbc:h2:mem:token_quota;DB_CLOSE_DELAY=-1", "sa", "");
        jdbc = new JdbcTemplate(dataSource);
        jdbc.execute("DROP TABLE IF EXISTS tenant");
        jdbc.execute("DROP TABLE IF EXISTS qa_call_log");
        jdbc.execute(DDL_TENANT);
        jdbc.execute(DDL_CALL);
        jdbc.update("INSERT INTO tenant (id, code, name, status, daily_token_limit, deleted) "
                + "VALUES (1, 'acme', 'Acme', 'ENABLED', 100000, 0)");
        jdbc.update("INSERT INTO tenant (id, code, name, status, daily_token_limit, deleted) "
                + "VALUES (2, 'open', 'Open', 'ENABLED', 0, 0)");
        guard = new JdbcTokenQuotaGuard(jdbc);
    }

    private void generatedCall(long tenantId, int promptTokens, int completionTokens, LocalDateTime at) {
        jdbc.update(
                "INSERT INTO qa_call_log (tenant_id, source, prompt_tokens, completion_tokens, created_at) "
                        + "VALUES (?, 'GENERATED', ?, ?, ?)",
                tenantId,
                promptTokens,
                completionTokens,
                Timestamp.valueOf(at));
    }

    @Test
    @DisplayName("当日已用 = prompt + completion 合计，只算生成请求")
    void sumsTokensUsedToday() {
        generatedCall(1, 100, 20, LocalDateTime.now().minusMinutes(5));
        generatedCall(1, 50, 10, LocalDateTime.now().minusMinutes(2));

        TokenQuotaGuard.TokenQuota quota = guard.quotaOf(1L);

        assertThat(quota).isNotNull();
        assertThat(quota.limited()).isTrue();
        assertThat(quota.dailyLimit()).isEqualTo(100000);
        assertThat(quota.usedToday()).isEqualTo(180);
        assertThat(quota.remaining()).isEqualTo(100000 - 180);
    }

    @Test
    @DisplayName("昨日记录不计入今日用量")
    void ignoresCallsBeforeToday() {
        generatedCall(1, 999, 999, LocalDate.now().minusDays(1).atTime(23, 59));

        TokenQuotaGuard.TokenQuota quota = guard.quotaOf(1L);

        assertThat(quota.usedToday()).isZero();
    }

    @Test
    @DisplayName("未设额度时 limited=false，remaining=-1 表示不限")
    void unlimitedTenantReportsUnlimited() {
        TokenQuotaGuard.TokenQuota quota = guard.quotaOf(2L);

        assertThat(quota).isNotNull();
        assertThat(quota.limited()).isFalse();
        assertThat(quota.remaining()).isEqualTo(-1);
    }

    @Test
    @DisplayName("额度用完判定：used >= limit 时为 exhausted")
    void exhaustedOnlyWhenUsedReachesLimit() {
        generatedCall(1, 100000, 0, LocalDateTime.now());

        TokenQuotaGuard.TokenQuota quota = guard.quotaOf(1L);

        assertThat(quota.exhausted()).isTrue();
    }

    @Test
    @DisplayName("租户不存在时返回 null，调用方放行")
    void missingTenantReturnsNull() {
        assertThat(guard.quotaOf(404L)).isNull();
    }
}
