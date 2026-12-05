package com.faqplatform.statistic;

import com.faqplatform.core.audit.AuditAction;
import com.faqplatform.core.web.Limits;
import com.faqplatform.core.web.PageResult;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

/**
 * 审计日志查询。
 *
 * <p>两条查询路径：租户侧只看自己（{@link #page}），平台侧跨租户检索（{@link #pageCross}）。
 * 平台侧的“全部租户”必须显式传入 {@code tenantId = null} 才会放开，
 * 而不是省略条件——避免某个调用点漏传参数导致越权看到别家数据。</p>
 */
public class AuditLogQuery {

    private static final String COLUMNS = "id, tenant_id, action, target, detail, operator, created_at";

    private final JdbcTemplate jdbcTemplate;

    public AuditLogQuery(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /**
     * @param action 动作过滤，取值见 {@link AuditAction}；空表示不过滤，非法值 400
     */
    public PageResult<AuditEntry> page(Long tenantId, String action, int page, int size) {
        return query(new AuditFilter(tenantId, action, null, null, null), page, size, true);
    }

    /**
     * 租户内检索：租户号必须由调用方绑定，另可按动作 / 操作人 / 时间区间过滤。
     *
     * @param filter 其 {@code tenantId} 必须是当前租户，为 null 时返回空页
     */
    public PageResult<AuditEntry> page(AuditFilter filter, int page, int size) {
        return query(filter, page, size, true);
    }

    /**
     * 跨租户检索：平台管理员按租户、动作、操作人、时间区间组合过滤。
     *
     * @param filter tenantId 为 null 表示全部租户
     */
    public PageResult<AuditEntry> pageCross(AuditFilter filter, int page, int size) {
        return query(filter, page, size, false);
    }

    private PageResult<AuditEntry> query(AuditFilter filter, int page, int size, boolean tenantRequired) {
        int safePage = Limits.page(page);
        int safeSize = Limits.size(size);
        AuditFilter actual = filter == null ? new AuditFilter(null, null, null, null, null) : filter;

        StringBuilder where = new StringBuilder(" WHERE 1 = 1");
        List<Object> params = new ArrayList<>();
        if (actual.tenantId() != null) {
            where.append(" AND tenant_id = ?");
            params.add(actual.tenantId());
        } else if (tenantRequired && actual.tenantId() == null) {
            // 租户侧调用必须带租户号；这里不抛异常而是返回空页，语义上「不属于你的租户」
            where.append(" AND 1 = 0");
        }
        AuditAction actionFilter = AuditAction.parse(actual.action(), "action");
        if (actionFilter != null) {
            where.append(" AND action = ?");
            params.add(actionFilter.name());
        }
        if (actual.operator() != null && !actual.operator().isBlank()) {
            where.append(" AND operator LIKE ? ESCAPE '!'");
            params.add("%" + escapeLike(actual.operator().trim()) + "%");
        }
        if (actual.from() != null) {
            where.append(" AND created_at >= ?");
            params.add(Timestamp.valueOf(actual.from().atStartOfDay()));
        }
        if (actual.to() != null) {
            where.append(" AND created_at < ?");
            params.add(Timestamp.valueOf(actual.to().plusDays(1).atStartOfDay()));
        }

        Long total =
                jdbcTemplate.queryForObject("SELECT COUNT(1) FROM audit_log" + where, Long.class, params.toArray());
        List<Object> pageParams = new ArrayList<>(params);
        pageParams.add(safeSize);
        pageParams.add((safePage - 1) * safeSize);
        List<AuditEntry> records = jdbcTemplate.query(
                "SELECT " + COLUMNS + " FROM audit_log" + where + " ORDER BY id DESC LIMIT ? OFFSET ?",
                ROW_MAPPER,
                pageParams.toArray());
        return PageResult.of(total == null ? 0 : total, safePage, safeSize, records);
    }

    /** 与 FaqService 同一套 LIKE 转义规则：{@code !} 在 MySQL 与 H2 里都只是普通字符。 */
    private static String escapeLike(String raw) {
        return raw.replace("!", "!!").replace("%", "!%").replace("_", "!_");
    }

    private static final RowMapper<AuditEntry> ROW_MAPPER = (rs, rowNum) -> {
        Timestamp createdAt = rs.getTimestamp("created_at");
        long tenantId = rs.getLong("tenant_id");
        Long tenant = rs.wasNull() ? null : tenantId;
        return new AuditEntry(
                rs.getLong("id"),
                tenant,
                rs.getString("action"),
                rs.getString("target"),
                rs.getString("detail"),
                rs.getString("operator"),
                createdAt == null ? null : createdAt.toInstant());
    };

    /**
     * 审计检索条件。
     *
     * @param tenantId 租户；平台侧 null 表示全部租户
     * @param action   动作，空表示不过滤
     * @param operator 操作人，子串匹配
     * @param from     起始日期（含）
     * @param to       结束日期（含）
     */
    public record AuditFilter(Long tenantId, String action, String operator, LocalDate from, LocalDate to) {}

    /**
     * 一条审计记录，action 取值见 AuditAction。
     *
     * @param tenantId 租户；平台级操作为 null
     */
    public record AuditEntry(
            Long id, Long tenantId, String action, String target, String detail, String operator, Instant createdAt) {

        /** 兼容旧调用（不关心租户号的场景）。 */
        public AuditEntry(Long id, String action, String target, String detail, String operator, Instant createdAt) {
            this(id, null, action, target, detail, operator, createdAt);
        }
    }

    /** 供控制器复用的时间区间校验：起始不得晚于结束。 */
    public static void checkRange(LocalDate from, LocalDate to) {
        if (from != null && to != null && from.isAfter(to)) {
            throw new com.faqplatform.core.exception.BizException(
                    com.faqplatform.core.exception.ErrorCode.PARAM_INVALID, "起始日期不能晚于结束日期");
        }
    }
}
