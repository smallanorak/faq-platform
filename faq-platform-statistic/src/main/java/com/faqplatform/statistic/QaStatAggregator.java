package com.faqplatform.statistic;

import java.sql.Date;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 问答统计日聚合。
 * <p>把 {@code qa_call_log} / {@code faq_feedback} 的明细按「租户 + 日」收敛进 {@code qa_stat_daily}。
 * 聚合是幂等的：同一日期重复执行结果一致，所以多实例同时跑定时任务不会写坏数据。</p>
 * <p>写入采用「先 UPDATE，未命中再 INSERT，撞唯一键回退 UPDATE」，不依赖
 * {@code ON DUPLICATE KEY UPDATE}，便于在 H2 上也跑通测试。</p>
 */
public class QaStatAggregator {

    private static final Logger log = LoggerFactory.getLogger(QaStatAggregator.class);

    /** %s 处拼租户过滤（空串或 " AND tenant_id = ?"），只为让全量与单租户共用一条语句。 */
    private static final String SQL_CALL_STAT = "SELECT tenant_id, COUNT(1) AS total, "
            + "COALESCE(SUM(CASE WHEN source = 'FAQ' THEN 1 ELSE 0 END), 0) AS faq_hits, "
            + "COALESCE(SUM(CASE WHEN source = 'FALLBACK' THEN 1 ELSE 0 END), 0) AS fallbacks, "
            + "COALESCE(SUM(CASE WHEN source = 'GENERATED' THEN 1 ELSE 0 END), 0) AS generated_count, "
            + "COALESCE(SUM(CASE WHEN source = 'REJECTED' THEN 1 ELSE 0 END), 0) AS rejected, "
            + "COALESCE(SUM(CASE WHEN source <> 'REJECTED' THEN 1 ELSE 0 END), 0) AS billable_calls, "
            + "COALESCE(SUM(COALESCE(prompt_tokens, 0)), 0) AS prompt_tokens, "
            + "COALESCE(SUM(COALESCE(completion_tokens, 0)), 0) AS completion_tokens, "
            + "COALESCE(SUM(cost_ms), 0) AS cost_sum "
            + "FROM qa_call_log WHERE created_at >= ? AND created_at < ?%s GROUP BY tenant_id";

    private static final String SQL_FEEDBACK_STAT = "SELECT tenant_id, COUNT(1) AS negative_count "
            + "FROM faq_feedback WHERE useful = 0 AND created_at >= ? AND created_at < ?%s GROUP BY tenant_id";

    private static final String TENANT_FILTER = " AND tenant_id = ?";

    private static final String SQL_UPDATE = "UPDATE qa_stat_daily SET total = ?, faq_hits = ?, fallbacks = ?, "
            + "generated_count = ?, rejected = ?, billable_calls = ?, prompt_tokens = ?, completion_tokens = ?, "
            + "cost_ms_sum = ?, negative_feedback = ? "
            + "WHERE tenant_id = ? AND stat_date = ?";

    private static final String SQL_INSERT = "INSERT INTO qa_stat_daily "
            + "(tenant_id, stat_date, total, faq_hits, fallbacks, generated_count, rejected, "
            + "billable_calls, prompt_tokens, completion_tokens, cost_ms_sum, negative_feedback) "
            + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";

    private final JdbcTemplate jdbcTemplate;

    public QaStatAggregator(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /**
     * 聚合某一天，返回写入的租户行数。没有任何调用日志的日期不做处理，保留历史值。
     */
    public int aggregate(LocalDate date) {
        return aggregate(null, date);
    }

    /**
     * 聚合某一天；{@code tenantId} 非空时只处理该租户，供管理端补算历史区间使用。
     */
    public int aggregate(Long tenantId, LocalDate date) {
        if (date == null) {
            return 0;
        }
        Timestamp from = Timestamp.valueOf(date.atStartOfDay());
        Timestamp to = Timestamp.valueOf(date.plusDays(1).atStartOfDay());
        boolean singleTenant = tenantId != null;
        Object[] args = singleTenant ? new Object[] {from, to, tenantId} : new Object[] {from, to};
        String callSql = String.format(SQL_CALL_STAT, singleTenant ? TENANT_FILTER : "");
        String feedbackSql = String.format(SQL_FEEDBACK_STAT, singleTenant ? TENANT_FILTER : "");

        Map<Long, Row> rows = new HashMap<>();
        jdbcTemplate.query(
                callSql,
                rs -> {
                    long rowTenantId = rs.getLong("tenant_id");
                    rows.put(
                            rowTenantId,
                            new Row(
                                    rowTenantId,
                                    rs.getLong("total"),
                                    rs.getLong("faq_hits"),
                                    rs.getLong("fallbacks"),
                                    rs.getLong("generated_count"),
                                    rs.getLong("rejected"),
                                    rs.getLong("billable_calls"),
                                    rs.getLong("prompt_tokens"),
                                    rs.getLong("completion_tokens"),
                                    rs.getLong("cost_sum"),
                                    0));
                },
                args);
        jdbcTemplate.query(
                feedbackSql,
                rs -> {
                    long rowTenantId = rs.getLong("tenant_id");
                    long negative = rs.getLong("negative_count");
                    rows.merge(
                            rowTenantId,
                            new Row(rowTenantId, 0, 0, 0, 0, 0, 0, 0, 0, 0, negative),
                            (left, right) -> left.withNegative(right.negative()));
                },
                args);
        if (rows.isEmpty()) {
            return 0;
        }

        Date statDate = Date.valueOf(date);
        Set<Long> written = new HashSet<>();
        for (Row row : rows.values()) {
            if (upsert(row, statDate)) {
                written.add(row.tenantId());
            }
        }
        log.debug("统计聚合完成：date={} 租户数={}", date, written.size());
        return written.size();
    }

    private boolean upsert(Row row, Date statDate) {
        int updated = jdbcTemplate.update(
                SQL_UPDATE,
                row.total(),
                row.faqHits(),
                row.fallbacks(),
                row.generated(),
                row.rejected(),
                row.billableCalls(),
                row.promptTokens(),
                row.completionTokens(),
                row.costSum(),
                row.negative(),
                row.tenantId(),
                statDate);
        if (updated > 0) {
            return true;
        }
        try {
            jdbcTemplate.update(
                    SQL_INSERT,
                    row.tenantId(),
                    statDate,
                    row.total(),
                    row.faqHits(),
                    row.fallbacks(),
                    row.generated(),
                    row.rejected(),
                    row.billableCalls(),
                    row.promptTokens(),
                    row.completionTokens(),
                    row.costSum(),
                    row.negative());
            return true;
        } catch (DuplicateKeyException ex) {
            // 并发下两个实例同时 INSERT：后到的回退为 UPDATE
            return jdbcTemplate.update(
                            SQL_UPDATE,
                            row.total(),
                            row.faqHits(),
                            row.fallbacks(),
                            row.generated(),
                            row.rejected(),
                            row.billableCalls(),
                            row.promptTokens(),
                            row.completionTokens(),
                            row.costSum(),
                            row.negative(),
                            row.tenantId(),
                            statDate)
                    > 0;
        }
    }

    /**
     * @param tenantId  租户
     * @param total     请求总数
     * @param faqHits   FAQ 命中数
     * @param fallbacks 兜底数
     * @param generated 生成数
     * @param rejected  被拒绝数
     * @param billableCalls 计费调用数（REJECTED 不计）
     * @param promptTokens 输入 token
     * @param completionTokens 输出 token
     * @param costSum   耗时合计
     * @param negative  负反馈数
     */
    private record Row(
            long tenantId,
            long total,
            long faqHits,
            long fallbacks,
            long generated,
            long rejected,
            long billableCalls,
            long promptTokens,
            long completionTokens,
            long costSum,
            long negative) {

        Row withNegative(long value) {
            return new Row(
                    tenantId,
                    total,
                    faqHits,
                    fallbacks,
                    generated,
                    rejected,
                    billableCalls,
                    promptTokens,
                    completionTokens,
                    costSum,
                    value);
        }
    }
}
