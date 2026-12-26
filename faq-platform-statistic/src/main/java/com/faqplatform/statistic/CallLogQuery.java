package com.faqplatform.statistic;

import com.faqplatform.core.web.Limits;
import com.faqplatform.core.web.PageResult;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 按 traceId 反查一条问答调用明细——排障入口。
 *
 * <p>统计类查询都是聚合口径（日/趋势/Top/用量），拿到用户给的 traceId 之后无处可查。
 * 这里补上最后一段：给定 traceId，返回当时问了什么、命中哪条 FAQ、耗时多少、有没有被点"没用"。</p>
 *
 * <p>同一 traceId 可能有不止一条（幂等回放、重试都会各落一行），取最近一条；
 * 要完整链路请按 {@code created_at} 升序再查（当前接口只回一条，够排障用）。</p>
 */
public class CallLogQuery {

    /**
     * 用子查询取反馈，不用 JOIN：一个 traceId 可能有多条反馈（不同 Idempotency-Key），
     * JOIN 会把主记录放大成多行，再取第一条就变成了"挑一行"而不是"取一条"。
     */
    private static final String COLUMNS = "SELECT l.trace_id, l.tenant_id, l.app_id, l.question, l.source, "
            + "l.top_score, l.hit_faq_id, f.question AS hit_question, l.cost_ms, "
            + "l.prompt_tokens, l.completion_tokens, l.created_at, "
            + "(SELECT fb.useful FROM faq_feedback fb WHERE fb.tenant_id = l.tenant_id AND fb.trace_id = l.trace_id "
            + " ORDER BY fb.id DESC LIMIT 1) AS useful, "
            + "(SELECT fb.remark FROM faq_feedback fb WHERE fb.tenant_id = l.tenant_id AND fb.trace_id = l.trace_id "
            + " ORDER BY fb.id DESC LIMIT 1) AS remark "
            + "FROM qa_call_log l LEFT JOIN faq_item f ON f.id = l.hit_faq_id AND f.tenant_id = l.tenant_id ";

    /** 租户侧：必须带 tenantId，跨租户查到别人的 trace 一律查不到。 */
    private static final String SQL_BY_TENANT =
            COLUMNS + "WHERE l.tenant_id = ? AND l.trace_id = ? ORDER BY l.id DESC LIMIT 1";

    /** 平台侧：不限定租户——客户报障时给的就是一个 traceId，运营并不知道它属于谁。 */
    private static final String SQL_ANY_TENANT = COLUMNS + "WHERE l.trace_id = ? ORDER BY l.id DESC LIMIT 1";

    private final JdbcTemplate jdbcTemplate;

    public CallLogQuery(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public Optional<CallLogDetail> findByTraceId(Long tenantId, String traceId) {
        return first(jdbcTemplate.query(SQL_BY_TENANT, CallLogQuery::map, tenantId, traceId));
    }

    public Optional<CallLogDetail> findByTraceId(String traceId) {
        return first(jdbcTemplate.query(SQL_ANY_TENANT, CallLogQuery::map, traceId));
    }

    /**
     * 租户内按落库时间倒序分页检索。
     *
     * @param tenantId 必须由调用方绑定；为 null 时返回空页而不是全量
     * @param source   来源过滤（FAQ / GENERATED / FALLBACK / REJECTED），空表示不过滤
     * @param from     起始自然日（含），可空
     * @param to       结束自然日（含），可空
     */
    public PageResult<CallLogDetail> page(
            Long tenantId, String source, LocalDate from, LocalDate to, int page, int size) {
        int safePage = Limits.page(page);
        int safeSize = Limits.size(size);
        if (tenantId == null) {
            return PageResult.of(0, safePage, safeSize, List.of());
        }
        StringBuilder where = new StringBuilder(" WHERE l.tenant_id = ?");
        List<Object> params = new ArrayList<>();
        params.add(tenantId);
        if (source != null && !source.isBlank()) {
            where.append(" AND l.source = ?");
            params.add(source.trim().toUpperCase(java.util.Locale.ROOT));
        }
        if (from != null) {
            where.append(" AND l.created_at >= ?");
            params.add(Timestamp.valueOf(from.atStartOfDay()));
        }
        if (to != null) {
            where.append(" AND l.created_at < ?");
            params.add(Timestamp.valueOf(to.plusDays(1).atStartOfDay()));
        }
        Long total = jdbcTemplate.queryForObject(
                "SELECT COUNT(1) FROM qa_call_log l" + where, Long.class, params.toArray());
        List<Object> pageParams = new ArrayList<>(params);
        pageParams.add(safeSize);
        pageParams.add((safePage - 1) * safeSize);
        List<CallLogDetail> records = jdbcTemplate.query(
                COLUMNS + where + " ORDER BY l.id DESC LIMIT ? OFFSET ?",
                CallLogQuery::map,
                pageParams.toArray());
        return PageResult.of(total == null ? 0 : total, safePage, safeSize, records);
    }

    private static Optional<CallLogDetail> first(List<CallLogDetail> rows) {
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    private static CallLogDetail map(java.sql.ResultSet rs, int rowNum) throws java.sql.SQLException {
        Timestamp createdAt = rs.getTimestamp("created_at");
        return new CallLogDetail(
                rs.getString("trace_id"),
                rs.getLong("tenant_id"),
                rs.getString("app_id"),
                rs.getString("question"),
                rs.getString("source"),
                rs.getDouble("top_score"),
                // 用 getObject(..., Class) 而不是 getLong + wasNull：后者一旦中间再取别的列就会失效
                rs.getObject("hit_faq_id", Long.class),
                rs.getString("hit_question"),
                rs.getInt("cost_ms"),
                rs.getObject("prompt_tokens", Integer.class),
                rs.getObject("completion_tokens", Integer.class),
                createdAt == null ? null : createdAt.toInstant(),
                rs.getObject("useful", Boolean.class),
                rs.getString("remark"));
    }

    /**
     * @param traceId       链路 ID（雪花，18–19 位十进制字符串）
     * @param tenantId      所属租户；平台侧查询时也返回，方便定位
     * @param appId         调用方应用标识
     * @param question      提问原文；被安全策略拦截时是 {@code [已拦截] 长度=N}
     * @param source        FAQ / GENERATED / FALLBACK / REJECTED
     * @param topScore      最高召回分
     * @param hitFaqId      命中的 FAQ ID，未命中为 null
     * @param hitFaqQuestion 命中 FAQ 的标准问题（左连 faq_item，已删除的 FAQ 也能取到）
     * @param costMs        服务端耗时
     * @param promptTokens  提示词 token 数；非生成请求为 null
     * @param completionTokens 生成 token 数；非生成请求或服务端未返回为 null
     * @param createdAt     落库时间
     * @param useful        反馈结论：true 有用 / false 没用 / null 未反馈
     * @param remark        反馈备注
     */
    public record CallLogDetail(
            String traceId,
            Long tenantId,
            String appId,
            String question,
            String source,
            double topScore,
            Long hitFaqId,
            String hitFaqQuestion,
            int costMs,
            Integer promptTokens,
            Integer completionTokens,
            Instant createdAt,
            Boolean useful,
            String remark) {}
}
