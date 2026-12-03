package com.faqplatform.faq.service;

import com.faqplatform.core.model.FaqDoc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * FAQ 版本快照：发布时写入快照，支持历史查看与回滚。
 * <p>版本号来自 {@code faq_item.version} 的自增，写快照与自增在同一事务内完成，
 * 保证同一 FAQ 的版本号连续且不重复。</p>
 */
public class FaqVersionService {

    private static final String SQL_BUMP_VERSION =
            "UPDATE faq_item SET version = version + 1 WHERE tenant_id = ? AND id = ? AND deleted = 0";

    private static final String SQL_CURRENT_VERSION =
            "SELECT version FROM faq_item WHERE tenant_id = ? AND id = ? AND deleted = 0";

    private static final String SQL_INSERT = "INSERT INTO faq_version "
            + "(tenant_id, faq_id, version, snapshot, created_by) VALUES (?, ?, ?, ?, ?)";

    private static final String SQL_COUNT = "SELECT COUNT(1) FROM faq_version "
            + "WHERE tenant_id = ? AND faq_id = ?";

    private static final String SQL_LIST = "SELECT version, snapshot, created_by, created_at FROM faq_version "
            + "WHERE tenant_id = ? AND faq_id = ? ORDER BY version DESC LIMIT ?";

    private static final String SQL_FIND = "SELECT version, snapshot, created_by, created_at FROM faq_version "
            + "WHERE tenant_id = ? AND faq_id = ? AND version = ?";

    private final JdbcTemplate jdbcTemplate;

    public FaqVersionService(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /**
     * 记录一个版本快照，返回该快照的版本号。
     * <p>首次发布沿用 {@code faq_item.version} 的初始值（避免出现空缺的 v1），
     * 之后每次发布在自增后的新版本号上落快照。</p>
     */
    public int snapshot(Long tenantId, Long faqId, String snapshotJson, String operator) {
        Long existing = jdbcTemplate.queryForObject(SQL_COUNT, Long.class, tenantId, faqId);
        int version;
        if (existing == null || existing == 0) {
            Integer current = jdbcTemplate.queryForObject(SQL_CURRENT_VERSION, Integer.class, tenantId, faqId);
            if (current == null) {
                throw new com.faqplatform.core.exception.BizException(
                        com.faqplatform.core.exception.ErrorCode.FAQ_NOT_FOUND);
            }
            version = current;
        } else {
            int updated = jdbcTemplate.update(SQL_BUMP_VERSION, tenantId, faqId);
            if (updated == 0) {
                throw new com.faqplatform.core.exception.BizException(
                        com.faqplatform.core.exception.ErrorCode.FAQ_NOT_FOUND);
            }
            Integer bumped = jdbcTemplate.queryForObject(SQL_CURRENT_VERSION, Integer.class, tenantId, faqId);
            if (bumped == null) {
                throw new com.faqplatform.core.exception.BizException(
                        com.faqplatform.core.exception.ErrorCode.FAQ_NOT_FOUND);
            }
            version = bumped;
        }
        jdbcTemplate.update(SQL_INSERT, tenantId, faqId, version, snapshotJson, operator);
        return version;
    }

    public List<VersionView> list(Long tenantId, Long faqId, int limit) {
        return jdbcTemplate.query(SQL_LIST, ROW_MAPPER, tenantId, faqId, Math.min(Math.max(limit, 1), 100));
    }

    public Optional<VersionView> find(Long tenantId, Long faqId, int version) {
        List<VersionView> rows = jdbcTemplate.query(SQL_FIND, ROW_MAPPER, tenantId, faqId, version);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    private static final RowMapper<VersionView> ROW_MAPPER = (rs, rowNum) -> {
        Timestamp createdAt = rs.getTimestamp("created_at");
        return new VersionView(rs.getInt("version"), rs.getString("snapshot"),
                rs.getString("created_by"), createdAt == null ? null : createdAt.toInstant());
    };

    /**
     * @param version   版本号
     * @param snapshot  快照 JSON
     * @param createdBy 操作人
     * @param createdAt 创建时间
     */
    public record VersionView(int version, String snapshot, String createdBy, Instant createdAt) {
    }
}
