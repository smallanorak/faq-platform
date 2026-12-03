package com.faqplatform.statistic;

import com.faqplatform.core.web.PageResult;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * 审计日志查询。
 */
public class AuditLogQuery {

    private static final String COLUMNS = "id, action, target, detail, operator, created_at";

    private final JdbcTemplate jdbcTemplate;

    public AuditLogQuery(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public PageResult<AuditEntry> page(Long tenantId, String action, int page, int size) {
        int safePage = Math.max(page, 1);
        int safeSize = Math.min(Math.max(size, 1), 200);
        StringBuilder where = new StringBuilder(" WHERE tenant_id = ?");
        List<Object> params = new ArrayList<>();
        params.add(tenantId);
        if (action != null && !action.isBlank()) {
            where.append(" AND action = ?");
            params.add(action.trim().toUpperCase());
        }
        Long total = jdbcTemplate.queryForObject("SELECT COUNT(1) FROM audit_log" + where,
                Long.class, params.toArray());
        List<Object> pageParams = new ArrayList<>(params);
        pageParams.add(safeSize);
        pageParams.add((safePage - 1) * safeSize);
        List<AuditEntry> records = jdbcTemplate.query(
                "SELECT " + COLUMNS + " FROM audit_log" + where + " ORDER BY id DESC LIMIT ? OFFSET ?",
                ROW_MAPPER, pageParams.toArray());
        return PageResult.of(total == null ? 0 : total, safePage, safeSize, records);
    }

    private static final RowMapper<AuditEntry> ROW_MAPPER = (rs, rowNum) -> {
        Timestamp createdAt = rs.getTimestamp("created_at");
        return new AuditEntry(rs.getLong("id"), rs.getString("action"), rs.getString("target"),
                rs.getString("detail"), rs.getString("operator"),
                createdAt == null ? null : createdAt.toInstant());
    };

    public record AuditEntry(Long id, String action, String target, String detail,
                             String operator, Instant createdAt) {
    }
}
