package com.faqplatform.statistic;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.sql.Timestamp;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ScriptUtils;

class CallLogQueryTest {

    private JdbcTemplate jdbc;
    private CallLogQuery query;

    @BeforeEach
    void setUp() throws Exception {
        DriverManagerDataSource dataSource = new DriverManagerDataSource(
                "jdbc:h2:mem:call-log-" + System.nanoTime() + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
        this.jdbc = new JdbcTemplate(dataSource);
        try (Connection connection = dataSource.getConnection()) {
            ScriptUtils.executeSqlScript(connection, new ClassPathResource("schema-h2.sql"));
        }
        this.query = new CallLogQuery(jdbc);
    }

    @Test
    @DisplayName("命中：字段齐全，命中 FAQ 的问题文本被带出")
    void returnsFullDetail() {
        insertFaq(1L, 44L, "如何重置密码");
        insertLog(1L, "T-1", "怎么重置密码", "FAQ", 0.98, 44L, 7L);
        insertFeedback(1L, "T-1", 0, "答得不准");

        CallLogQuery.CallLogDetail detail = query.findByTraceId(1L, "T-1").orElseThrow();

        assertEquals("T-1", detail.traceId());
        assertEquals(1L, detail.tenantId());
        assertEquals("demo-app", detail.appId());
        assertEquals("怎么重置密码", detail.question());
        assertEquals("FAQ", detail.source());
        assertEquals(0.98, detail.topScore(), 0.0001);
        assertEquals(44L, detail.hitFaqId());
        assertEquals("如何重置密码", detail.hitFaqQuestion());
        assertEquals(7L, detail.costMs());
        assertNotNull(detail.createdAt());
        assertEquals(Boolean.FALSE, detail.useful());
        assertEquals("答得不准", detail.remark());
    }

    @Test
    @DisplayName("租户隔离：别的租户查同一个 traceId 查不到")
    void tenantScopedLookupDoesNotLeak() {
        insertFaq(1L, 44L, "如何重置密码");
        insertLog(1L, "T-1", "问题", "FAQ", 0.9, 44L, 5L);

        assertTrue(query.findByTraceId(1L, "T-1").isPresent());
        assertTrue(query.findByTraceId(2L, "T-1").isEmpty(), "租户 2 不得看到租户 1 的调用记录");
    }

    @Test
    @DisplayName("平台侧：不限定租户即可查到，返回里带 tenantId 用于定位")
    void platformLookupSpansTenants() {
        insertLog(9L, "T-9", "客户报障的问题", "FALLBACK", 0.31, null, 12L);

        CallLogQuery.CallLogDetail detail = query.findByTraceId("T-9").orElseThrow();

        assertEquals(9L, detail.tenantId());
        assertEquals("FALLBACK", detail.source());
        assertNull(detail.hitFaqId());
        assertNull(detail.hitFaqQuestion());
        assertEquals(0.31, detail.topScore(), 0.0001);
    }

    @Test
    @DisplayName("没有反馈时 useful 是 null，而不是 false")
    void missingFeedbackKeepsNull() {
        insertLog(1L, "T-2", "没人点过反馈", "FALLBACK", 0.2, null, 3L);

        CallLogQuery.CallLogDetail detail = query.findByTraceId(1L, "T-2").orElseThrow();

        assertNull(detail.useful(), "未反馈与「反馈为没用」必须能区分");
        assertNull(detail.remark());
    }

    @Test
    @DisplayName("同一 traceId 有多条（幂等回放/重试）时取最新一条")
    void picksLatestWhenDuplicated() {
        insertLog(1L, "T-3", "第一次", "FAQ", 0.9, null, 5L);
        insertLog(1L, "T-3", "第二次", "FAQ", 0.9, null, 6L);

        CallLogQuery.CallLogDetail detail = query.findByTraceId(1L, "T-3").orElseThrow();

        assertEquals("第二次", detail.question());
    }

    @Test
    @DisplayName("命中 FAQ 已被删除，问题文本仍能带出（左连不筛 deleted）")
    void stillShowsQuestionOfDeletedFaq() {
        insertFaq(1L, 45L, "已下线的老问题");
        jdbc.update("UPDATE faq_item SET deleted = 1 WHERE id = 45");
        insertLog(1L, "T-4", "老问题", "FAQ", 0.95, 45L, 4L);

        CallLogQuery.CallLogDetail detail = query.findByTraceId(1L, "T-4").orElseThrow();

        assertEquals("已下线的老问题", detail.hitFaqQuestion(), "排障要看的是当时命中哪条，FAQ 后来被删不该让这条记录变成孤儿");
    }

    @Test
    @DisplayName("查不存在的 traceId 返回空 Optional，不是抛异常")
    void unknownTraceIdReturnsEmpty() {
        assertFalse(query.findByTraceId(1L, "NOPE").isPresent());
    }

    @Test
    @DisplayName("生成类答案带回 token 用量，非生成类为 null")
    void returnsTokenUsageOnlyForGenerated() {
        insertLogWithTokens(1L, "T-G", "开放问题", "GENERATED", 0.1, 12, 5);
        insertLog(1L, "T-F", "命中问题", "FAQ", 0.9, null, 4L);

        CallLogQuery.CallLogDetail generated = query.findByTraceId(1L, "T-G").orElseThrow();
        CallLogQuery.CallLogDetail faq = query.findByTraceId(1L, "T-F").orElseThrow();

        assertEquals(12, generated.promptTokens());
        assertEquals(5, generated.completionTokens());
        assertNull(faq.promptTokens(), "FAQ 直出没有生成用量，应为 null 而不是 0");
        assertNull(faq.completionTokens());
    }

    private void insertFaq(Long tenantId, Long id, String question) {
        jdbc.update(
                "INSERT INTO faq_item (id, tenant_id, question, question_hash, answer, answer_type, weight, status, deleted) "
                        + "VALUES (?, ?, ?, ?, '答案', 'TEXT', 0, 'PUBLISHED', 0)",
                id,
                tenantId,
                question,
                "h" + id);
    }

    private void insertLog(
            Long tenantId, String traceId, String question, String source, double score, Long hitFaqId, long costMs) {
        jdbc.update(
                "INSERT INTO qa_call_log (tenant_id, app_id, trace_id, question, source, top_score, hit_faq_id, cost_ms, created_at) "
                        + "VALUES (?, 'demo-app', ?, ?, ?, ?, ?, ?, ?)",
                tenantId,
                traceId,
                question,
                source,
                score,
                hitFaqId,
                (int) costMs,
                new Timestamp(System.currentTimeMillis()));
    }

    private void insertLogWithTokens(
            Long tenantId,
            String traceId,
            String question,
            String source,
            double score,
            Integer promptTokens,
            Integer completionTokens) {
        jdbc.update(
                "INSERT INTO qa_call_log (tenant_id, app_id, trace_id, question, source, top_score, "
                        + "hit_faq_id, cost_ms, prompt_tokens, completion_tokens, created_at) "
                        + "VALUES (?, 'demo-app', ?, ?, ?, ?, NULL, 9, ?, ?, ?)",
                tenantId,
                traceId,
                question,
                source,
                score,
                promptTokens,
                completionTokens,
                new Timestamp(System.currentTimeMillis()));
    }

    private void insertFeedback(Long tenantId, String traceId, int useful, String remark) {
        jdbc.update(
                "INSERT INTO faq_feedback (tenant_id, trace_id, useful, remark, created_at) VALUES (?, ?, ?, ?, ?)",
                tenantId,
                traceId,
                useful,
                remark,
                new Timestamp(System.currentTimeMillis()));
    }
}
