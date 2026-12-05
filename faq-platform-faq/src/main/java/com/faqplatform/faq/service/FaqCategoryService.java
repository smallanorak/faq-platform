package com.faqplatform.faq.service;

import com.faqplatform.core.audit.AuditAction;
import com.faqplatform.core.event.FaqAuditEvent;
import com.faqplatform.core.exception.BizException;
import com.faqplatform.core.exception.ErrorCode;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.sql.Types;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;

/**
 * FAQ 分类：树形结构，租户内隔离。
 * <p>用于给 FAQ 归类；删除前必须确认没有 FAQ 引用，避免出现悬空分类。</p>
 */
public class FaqCategoryService {

    private static final String SQL_LIST = "SELECT id, parent_id, name, sort_no FROM faq_category "
            + "WHERE tenant_id = ? AND deleted = 0 ORDER BY sort_no, id";

    private static final String SQL_FIND =
            "SELECT id, parent_id, name, sort_no FROM faq_category " + "WHERE tenant_id = ? AND id = ? AND deleted = 0";

    private static final String SQL_INSERT =
            "INSERT INTO faq_category (tenant_id, parent_id, name, sort_no) " + "VALUES (?, ?, ?, ?)";

    private static final String SQL_UPDATE = "UPDATE faq_category SET parent_id = ?, name = ?, sort_no = ? "
            + "WHERE tenant_id = ? AND id = ? AND deleted = 0";

    private static final String SQL_SOFT_DELETE =
            "UPDATE faq_category SET deleted = 1 " + "WHERE tenant_id = ? AND id = ? AND deleted = 0";

    private static final String SQL_COUNT_CHILDREN =
            "SELECT COUNT(1) FROM faq_category " + "WHERE tenant_id = ? AND parent_id = ? AND deleted = 0";

    private static final String SQL_COUNT_FAQ =
            "SELECT COUNT(1) FROM faq_item " + "WHERE tenant_id = ? AND category_id = ? AND deleted = 0";

    /** 分类树最大层级，超出即认为数据异常，防止历史脏数据导致死循环。 */
    private static final int MAX_DEPTH = 50;

    private final JdbcTemplate jdbcTemplate;
    private final ApplicationEventPublisher eventPublisher;

    public FaqCategoryService(JdbcTemplate jdbcTemplate, ApplicationEventPublisher eventPublisher) {
        this.jdbcTemplate = jdbcTemplate;
        this.eventPublisher = eventPublisher;
    }

    /** 返回扁平列表（含 parentId），由调用方按需组装树，避免深递归。 */
    public List<CategoryView> list(Long tenantId) {
        return jdbcTemplate.query(SQL_LIST, ROW_MAPPER, tenantId);
    }

    /** 组装为两级以上的树：根节点 parentId 为空。 */
    public List<CategoryNode> tree(Long tenantId) {
        List<CategoryView> flat = list(tenantId);
        Map<Long, CategoryNode> nodes = new LinkedHashMap<>();
        for (CategoryView view : flat) {
            nodes.put(
                    view.id(),
                    new CategoryNode(view.id(), view.parentId(), view.name(), view.sortNo(), new ArrayList<>()));
        }
        List<CategoryNode> roots = new ArrayList<>();
        for (CategoryNode node : nodes.values()) {
            CategoryNode parent = node.parentId() == null ? null : nodes.get(node.parentId());
            if (parent == null) {
                roots.add(node);
            } else {
                parent.children().add(node);
            }
        }
        return roots;
    }

    public CategoryView require(Long tenantId, Long id) {
        List<CategoryView> rows = jdbcTemplate.query(SQL_FIND, ROW_MAPPER, tenantId, id);
        if (rows.isEmpty()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "分类不存在：" + id);
        }
        return rows.get(0);
    }

    /** 校验分类归属本租户；为空表示不归类。 */
    public void checkCategory(Long tenantId, Long categoryId) {
        if (categoryId != null) {
            require(tenantId, categoryId);
        }
    }

    public Long create(Long tenantId, Long parentId, String name, Integer sortNo, String operator) {
        validateParent(tenantId, parentId, null);
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update(
                connection -> {
                    PreparedStatement ps = connection.prepareStatement(SQL_INSERT, Statement.RETURN_GENERATED_KEYS);
                    ps.setLong(1, tenantId);
                    if (parentId == null) {
                        ps.setNull(2, Types.BIGINT);
                    } else {
                        ps.setLong(2, parentId);
                    }
                    ps.setString(3, name);
                    ps.setInt(4, sortNo == null ? 0 : sortNo);
                    return ps;
                },
                keyHolder);
        Number key = keyHolder.getKey();
        if (key == null) {
            throw new BizException(ErrorCode.SYSTEM_ERROR, "创建分类失败：未获取到主键");
        }
        long id = key.longValue();
        audit(tenantId, AuditAction.CATEGORY_CREATE, id, "name=" + name + ",parentId=" + parentId, operator);
        return id;
    }

    public void update(Long tenantId, Long id, Long parentId, String name, Integer sortNo, String operator) {
        require(tenantId, id);
        if (id.equals(parentId)) {
            throw new BizException(ErrorCode.PARAM_INVALID, "分类不能挂到自己下面");
        }
        validateParent(tenantId, parentId, id);
        int updated = jdbcTemplate.update(SQL_UPDATE, parentId, name, sortNo == null ? 0 : sortNo, tenantId, id);
        if (updated == 0) {
            throw new BizException(ErrorCode.PARAM_INVALID, "分类不存在：" + id);
        }
        audit(
                tenantId,
                AuditAction.CATEGORY_UPDATE,
                id,
                "name=" + name + ",parentId=" + parentId + ",sortNo=" + sortNo,
                operator);
    }

    public void delete(Long tenantId, Long id, String operator) {
        require(tenantId, id);
        Long children = jdbcTemplate.queryForObject(SQL_COUNT_CHILDREN, Long.class, tenantId, id);
        if (children != null && children > 0) {
            throw new BizException(ErrorCode.PARAM_INVALID, "存在子分类，不能删除");
        }
        Long used = jdbcTemplate.queryForObject(SQL_COUNT_FAQ, Long.class, tenantId, id);
        if (used != null && used > 0) {
            throw new BizException(ErrorCode.PARAM_INVALID, "该分类下仍有 " + used + " 条 FAQ，不能删除");
        }
        jdbcTemplate.update(SQL_SOFT_DELETE, tenantId, id);
        audit(tenantId, AuditAction.CATEGORY_DELETE, id, "softDelete=true", operator);
    }

    private void audit(Long tenantId, AuditAction action, Long id, String detail, String operator) {
        eventPublisher.publishEvent(new FaqAuditEvent(
                tenantId, action.name(), "category:" + id, detail, operator == null ? "admin" : operator));
    }

    private void validateParent(Long tenantId, Long parentId, Long selfId) {
        if (parentId == null) {
            return;
        }
        CategoryView parent = require(tenantId, parentId);
        if (selfId == null) {
            return;
        }
        // 沿祖先链上溯，任何一层指回自己都是环（含自己挂自己）
        Long cursor = parent.id();
        int depth = 0;
        while (cursor != null && depth++ < MAX_DEPTH) {
            if (selfId.equals(cursor)) {
                throw new BizException(ErrorCode.PARAM_INVALID, "不允许形成循环分类");
            }
            CategoryView current = findQuietly(tenantId, cursor);
            cursor = current == null ? null : current.parentId();
        }
    }

    private CategoryView findQuietly(Long tenantId, Long id) {
        List<CategoryView> rows = jdbcTemplate.query(SQL_FIND, ROW_MAPPER, tenantId, id);
        return rows.isEmpty() ? null : rows.get(0);
    }

    private static final RowMapper<CategoryView> ROW_MAPPER = (rs, rowNum) -> {
        long rawParent = rs.getLong("parent_id");
        Long parentId = rs.wasNull() ? null : rawParent;
        return new CategoryView(rs.getLong("id"), parentId, rs.getString("name"), rs.getInt("sort_no"));
    };

    /** 分类扁平视图，由调用方按 parentId 自行组装树。 */
    public record CategoryView(Long id, Long parentId, String name, int sortNo) {}

    /** 分类树节点，children 为空表示叶子。 */
    public record CategoryNode(Long id, Long parentId, String name, int sortNo, List<CategoryNode> children) {}
}
