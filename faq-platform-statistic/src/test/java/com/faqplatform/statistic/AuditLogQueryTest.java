package com.faqplatform.statistic;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.faqplatform.core.exception.BizException;
import com.faqplatform.core.exception.ErrorCode;
import com.faqplatform.core.web.PageResult;
import java.sql.Connection;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ScriptUtils;

/**
 * 审计检索：租户侧只看自己、平台侧可跨租户，以及按动作 / 操作人 / 日期组合过滤。
 */
class AuditLogQueryTest {

    private JdbcTemplate jdbcTemplate;
    private AuditLogQuery query;

    private final LocalDate today = LocalDate.now();

    @BeforeEach
    void setUp() throws Exception {
        DriverManagerDataSource dataSource = new DriverManagerDataSource(
                "jdbc:h2:mem:audit-" + System.nanoTime() + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
        this.jdbcTemplate = new JdbcTemplate(dataSource);
        try (Connection connection = dataSource.getConnection()) {
            ScriptUtils.executeSqlScript(connection, new ClassPathResource("schema-h2.sql"));
        }
        this.query = new AuditLogQuery(jdbcTemplate);

        audit(1L, "FAQ_PUBLISH", "local-admin", "faq:1", today.atTime(9, 0));
        audit(1L, "APP_CREATE", "local-platform", "app:demo", today.atTime(10, 0));
        audit(2L, "FAQ_DELETE", "tenant2-admin", "faq:9", today.atTime(11, 0));
        audit(
                null,
                "TENANT_CREATE",
                "local-platform",
                "tenant:3",
                today.minusDays(2).atTime(8, 0));
    }

    @Test
    void tenantPageOnlySeesOwnTenant() {
        PageResult<AuditLogQuery.AuditEntry> page = query.page(1L, null, 1, 20);

        assertEquals(2L, page.total());
        assertTrue(page.records().stream().allMatch(e -> Long.valueOf(1L).equals(e.tenantId())), "租户侧不得看到别家的审计");
    }

    @Test
    void tenantPageWithoutTenantReturnsEmpty() {
        assertEquals(0L, query.page(null, null, 1, 20).total(), "租户侧缺租户号时返回空而不是全量");
    }

    @Test
    void crossTenantReturnsAllIncludingPlatformLevel() {
        PageResult<AuditLogQuery.AuditEntry> page =
                query.pageCross(new AuditLogQuery.AuditFilter(null, null, null, null, null), 1, 20);

        assertEquals(4L, page.total());
        assertTrue(page.records().stream().anyMatch(e -> e.tenantId() == null), "平台级操作的 tenantId 为 null");
        assertNull(page.records().get(0).tenantId(), "平台级操作最后插入，按 id 倒序排在第一");
    }

    @Test
    void filterByTenantActionAndOperator() {
        assertEquals(
                1L,
                query.pageCross(new AuditLogQuery.AuditFilter(1L, "FAQ_PUBLISH", null, null, null), 1, 20)
                        .total());
        assertEquals(
                2L,
                query.pageCross(new AuditLogQuery.AuditFilter(null, null, "platform", null, null), 1, 20)
                        .total(),
                "operator 是子串匹配");
        assertEquals(
                0L,
                query.pageCross(new AuditLogQuery.AuditFilter(1L, "FAQ_DELETE", null, null, null), 1, 20)
                        .total(),
                "动作与租户是 AND 关系");
    }

    @Test
    void filterByDateRangeIsInclusive() {
        PageResult<AuditLogQuery.AuditEntry> todayOnly =
                query.pageCross(new AuditLogQuery.AuditFilter(null, null, null, today, today), 1, 20);
        assertEquals(3L, todayOnly.total(), "结束日期含当天全部时刻");

        PageResult<AuditLogQuery.AuditEntry> twoDaysAgo = query.pageCross(
                new AuditLogQuery.AuditFilter(null, null, null, today.minusDays(2), today.minusDays(2)), 1, 20);
        assertEquals(1L, twoDaysAgo.total());

        assertEquals(
                1L,
                query.pageCross(
                                new AuditLogQuery.AuditFilter(null, null, null, today.minusDays(5), today.minusDays(1)),
                                1,
                                20)
                        .total(),
                "区间外的不该计入");
    }

    @Test
    void operatorWildcardIsEscaped() {
        audit(1L, "FAQ_IMPORT", "100%ops", "faq:import", today.atTime(12, 0));
        audit(1L, "FAQ_IMPORT", "1000ops", "faq:import", today.atTime(12, 1));

        assertEquals(
                1L,
                query.pageCross(new AuditLogQuery.AuditFilter(null, null, "100%", null, null), 1, 20)
                        .total(),
                "% 必须按字面匹配");
    }

    @Test
    void illegalActionRejected() {
        BizException ex = assertThrows(BizException.class, () -> query.page(1L, "NOT_AN_ACTION", 1, 20));
        assertEquals(ErrorCode.PARAM_INVALID, ex.errorCode());
    }

    @Test
    void rangeCheckRejectsReversedDates() {
        BizException ex = assertThrows(BizException.class, () -> AuditLogQuery.checkRange(today, today.minusDays(1)));
        assertEquals(ErrorCode.PARAM_INVALID, ex.errorCode());
    }

    @Test
    void entriesKeepInsertOrderDescending() {
        List<AuditLogQuery.AuditEntry> records = query.pageCross(
                        new AuditLogQuery.AuditFilter(1L, null, null, null, null), 1, 20)
                .records();

        assertEquals("APP_CREATE", records.get(0).action(), "按 id 倒序，最新在前");
    }

    private void audit(Long tenantId, String action, String operator, String target, LocalDateTime at) {
        jdbcTemplate.update(
                "INSERT INTO audit_log (tenant_id, operator, action, target, detail, created_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?)",
                tenantId,
                operator,
                action,
                target,
                "detail",
                Timestamp.valueOf(at));
    }
}
