package com.faqplatform.statistic;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/**
 * 未命中聚合：先把标点/空白/语气词的差异归并成同一个问题，再按次数排序。
 *
 * <p>归并的边界比归并本身更重要——换词型同义不能被合并，否则运营照着一条转草稿会漏掉另一批问题。</p>
 */
class FeedbackTodoQueryTest {

    private static final String DDL_CALL = "CREATE TABLE qa_call_log (id BIGINT AUTO_INCREMENT PRIMARY KEY, "
            + "tenant_id BIGINT, app_id VARCHAR(64), trace_id VARCHAR(64), question VARCHAR(500), "
            + "source VARCHAR(16), top_score DECIMAL(6,5) DEFAULT 0, hit_faq_id BIGINT, cost_ms INT DEFAULT 0, "
            + "created_at TIMESTAMP)";
    private static final String DDL_FEEDBACK = "CREATE TABLE faq_feedback (id BIGINT AUTO_INCREMENT PRIMARY KEY, "
            + "tenant_id BIGINT, trace_id VARCHAR(64), faq_id BIGINT, useful TINYINT, remark VARCHAR(500), "
            + "created_at TIMESTAMP)";

    private JdbcTemplate jdbc;
    private FeedbackTodoQuery query;

    @BeforeEach
    void setUp() {
        DriverManagerDataSource dataSource =
                new DriverManagerDataSource("jdbc:h2:mem:feedback_todo;DB_CLOSE_DELAY=-1", "sa", "");
        jdbc = new JdbcTemplate(dataSource);
        jdbc.execute("DROP TABLE IF EXISTS qa_call_log");
        jdbc.execute("DROP TABLE IF EXISTS faq_feedback");
        jdbc.execute(DDL_CALL);
        jdbc.execute(DDL_FEEDBACK);
        query = new FeedbackTodoQuery(jdbc);
    }

    @Test
    @DisplayName("标点、空白、句末语气词的差异归并成同一条")
    void mergesPunctuationAndWhitespaceVariants() {
        long tenant = 1L;
        // 「怎么重置密码」出现最多，所以它被选作代表写法
        insertCall(tenant, "怎么重置密码", 4);
        insertCall(tenant, "怎么重置密码？", 1);
        insertCall(tenant, "怎么 重置密码呢", 1);

        List<FeedbackTodoQuery.MissedItem> items = query.missed(tenant, 7, 20);

        assertThat(items).hasSize(1);
        FeedbackTodoQuery.MissedItem item = items.get(0);
        assertThat(item.count()).isEqualTo(6);
        assertThat(item.question()).isEqualTo("怎么重置密码");
        assertThat(item.variants()).containsExactlyInAnyOrder("怎么重置密码", "怎么重置密码？", "怎么 重置密码呢");
        assertThat(item.lastAt()).isNotNull();
    }

    @Test
    @DisplayName("换词型同义不合并：靠字符相似度硬合并会漏问题")
    void keepsDifferentWordingSeparate() {
        long tenant = 1L;
        insertCall(tenant, "怎么重置密码", 2);
        insertCall(tenant, "密码忘了怎么办", 1);

        List<FeedbackTodoQuery.MissedItem> items = query.missed(tenant, 7, 20);

        assertThat(items).hasSize(2);
        assertThat(items).extracting(FeedbackTodoQuery.MissedItem::question).containsExactly("怎么重置密码", "密码忘了怎么办");
    }

    @Test
    @DisplayName("按归并后的总次数排序，并尊重 limit")
    void sortsByMergedCountAndRespectsLimit() {
        long tenant = 1L;
        insertCall(tenant, "退款怎么处理", 1);
        insertCall(tenant, "退款怎么处理？", 1);
        insertCall(tenant, "发票怎么开", 5);

        List<FeedbackTodoQuery.MissedItem> items = query.missed(tenant, 7, 20);
        assertThat(items).extracting(FeedbackTodoQuery.MissedItem::count).containsExactly(5L, 2L);

        List<FeedbackTodoQuery.MissedItem> top1 = query.missed(tenant, 7, 1);
        assertThat(top1).hasSize(1);
        assertThat(top1.get(0).question()).isEqualTo("发票怎么开");
    }

    @Test
    @DisplayName("只统计本租户的 FALLBACK，命中与拒绝不进待办")
    void filtersTenantAndSource() {
        insertCall(1L, "怎么重置密码", 1);
        insertCall(2L, "别的租户的问题", 9);
        insertCallWithSource(1L, "已经答上的问题", "FAQ");
        insertCallWithSource(1L, "被拦下来的问题", "REJECTED");

        List<FeedbackTodoQuery.MissedItem> items = query.missed(1L, 7, 20);

        assertThat(items).extracting(FeedbackTodoQuery.MissedItem::question).containsExactly("怎么重置密码");
    }

    @Test
    @DisplayName("补同义问法按最近被问取未命中问题：只问过一次的新说法排在前面")
    void recentMissedOrdersByRecency() {
        long tenant = 1L;
        for (int i = 0; i < 5; i++) {
            insertCallAt(tenant, "怎么重置密码", 30);
        }
        insertCallAt(tenant, "云打印怎么配置", 1);

        List<FeedbackTodoQuery.MissedItem> recent = query.recentMissed(tenant, 7, 20);

        assertThat(recent).extracting(FeedbackTodoQuery.MissedItem::question).containsExactly("云打印怎么配置", "怎么重置密码");
        assertThat(recent.get(0).count()).isEqualTo(1);
        // 待办口径仍按次数排：同一条数据在待办里是另一个顺序
        assertThat(query.missed(tenant, 7, 20).get(0).question()).isEqualTo("怎么重置密码");
    }

    @Test
    @DisplayName("最近一次已经答上的说法不再算未命中，哪怕历史上失败过")
    void recentMissedKeepsOnlyStillFailing() {
        long tenant = 1L;
        insertCallAt(tenant, "云打印怎么配置", 5);
        jdbc.update(
                "INSERT INTO qa_call_log (tenant_id, trace_id, question, source, created_at) "
                        + "VALUES (?, ?, ?, ?, ?)",
                tenant,
                "t-fixed",
                "云打印怎么配置",
                "FAQ",
                Timestamp.valueOf(LocalDateTime.now().minusHours(1)));

        assertThat(query.recentMissed(tenant, 7, 20)).isEmpty();
        // 待办口径仍按历史失败统计，两条记录都会算进去
        assertThat(query.missed(tenant, 7, 20))
                .extracting(FeedbackTodoQuery.MissedItem::question)
                .containsExactly("云打印怎么配置");
    }

    @Test
    @DisplayName("负反馈明细照常返回，faqId 缺失时为 null 而不是 0")
    void returnsNegativeFeedback() {
        insertCall(1L, "怎么重置密码", 1);
        jdbc.update(
                "INSERT INTO faq_feedback (tenant_id, trace_id, faq_id, useful, remark, created_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?)",
                1L,
                "trace-a",
                null,
                0,
                "答非所问",
                Timestamp.valueOf(LocalDateTime.now().minusHours(1)));
        jdbc.update(
                "INSERT INTO faq_feedback (tenant_id, trace_id, faq_id, useful, remark, created_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?)",
                1L,
                "trace-b",
                0L,
                0,
                "序号为 0 的历史数据",
                Timestamp.valueOf(LocalDateTime.now().minusHours(2)));

        List<FeedbackTodoQuery.NegativeItem> negative = query.negative(1L, 7, 20);

        assertThat(negative).hasSize(2);
        assertThat(negative)
                .filteredOn(n -> "trace-a".equals(n.traceId()))
                .singleElement()
                .satisfies(n -> assertThat(n.faqId()).isNull());
    }

    @Test
    @DisplayName("归并键：全角、标点、纯符号都要收敛，空问题不能变成一条待办")
    void todoKeyNormalization() {
        assertThat(FeedbackTodoQuery.todoKey("怎么重置密码？")).isEqualTo("怎么重置密码");
        assertThat(FeedbackTodoQuery.todoKey("怎么重置密码")).isEqualTo("怎么重置密码");
        assertThat(FeedbackTodoQuery.todoKey("  怎么重置密码  ")).isEqualTo("怎么重置密码");
        assertThat(FeedbackTodoQuery.todoKey("怎么重置密码呢")).isEqualTo("怎么重置密码");
        assertThat(FeedbackTodoQuery.todoKey("怎么重置密码！！！")).isEqualTo("怎么重置密码");
        assertThat(FeedbackTodoQuery.todoKey("?？!！。，")).isEmpty();
        assertThat(FeedbackTodoQuery.todoKey(null)).isEmpty();
        assertThat(FeedbackTodoQuery.todoKey("   ")).isEmpty();
    }

    @Test
    @DisplayName("同一问题的变体超过 5 个时只留 5 个，代表写法仍取次数最多的")
    void capsVariantsButKeepsLabel() {
        long tenant = 1L;
        insertCall(tenant, "发票怎么开", 1);
        insertCall(tenant, "发票怎么开？", 1);
        insertCall(tenant, "发票怎么开！", 1);
        insertCall(tenant, "发票怎么开呢", 1);
        insertCall(tenant, "发票怎么开啊", 1);
        insertCall(tenant, "发票怎么开吧", 9);

        List<FeedbackTodoQuery.MissedItem> items = query.missed(tenant, 7, 20);

        assertThat(items).hasSize(1);
        assertThat(items.get(0).count()).isEqualTo(14);
        assertThat(items.get(0).question()).isEqualTo("发票怎么开吧");
        assertThat(items.get(0).variants()).hasSize(5);
    }

    private void insertCall(long tenantId, String question, int times) {
        for (int i = 0; i < times; i++) {
            insertCallWithSource(tenantId, question, "FALLBACK");
        }
    }

    /** 指定多少小时前调用过，用来验证按时间排序的口径。 */
    private void insertCallAt(long tenantId, String question, int hoursAgo) {
        jdbc.update(
                "INSERT INTO qa_call_log (tenant_id, trace_id, question, source, created_at) "
                        + "VALUES (?, ?, ?, ?, ?)",
                tenantId,
                "t-" + Instant.now().toEpochMilli() + "-" + System.nanoTime(),
                question,
                "FALLBACK",
                Timestamp.valueOf(LocalDateTime.now().minusHours(hoursAgo)));
    }

    private void insertCallWithSource(long tenantId, String question, String source) {
        jdbc.update(
                "INSERT INTO qa_call_log (tenant_id, trace_id, question, source, created_at) "
                        + "VALUES (?, ?, ?, ?, ?)",
                tenantId,
                "t-" + Instant.now().toEpochMilli() + "-" + System.nanoTime(),
                question,
                source,
                Timestamp.valueOf(LocalDateTime.now().minusHours(1)));
    }
}
