package com.faqplatform.tenant.service;

import com.faqplatform.core.context.TenantContext;
import com.faqplatform.core.context.TenantInfo;
import com.faqplatform.core.event.FaqAuditEvent;
import com.faqplatform.core.exception.BizException;
import com.faqplatform.core.exception.ErrorCode;
import com.faqplatform.core.tenant.TenantGuard;
import com.faqplatform.tenant.web.AdminTokenStore;
import java.security.SecureRandom;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 管理端令牌的在线治理：列表、创建、改角色/启停、轮换、吊销。
 *
 * <p>和 yml 的关系：表是唯一真相，yml 只在「表不可用」时兜底（见 {@link AdminTokenStore}）。
 * 因此这里做的每一次变更都立刻反映到鉴权结果上，不再需要重启。</p>
 *
 * <p>两条防呆：</p>
 * <ol>
 *   <li>只存 SHA-256 摘要，明文只在创建/轮换的响应里出现一次，之后任何接口都取不回。</li>
 *   <li>不允许吊销或停用「最后一个启用中的 TENANT_ADMIN 令牌」——那等于把管理台锁死，
 *       再恢复只能改配置重启。</li>
 * </ol>
 */
public class AdminTokenService {

    private static final Logger log = LoggerFactory.getLogger(AdminTokenService.class);

    private static final Pattern NAME_PATTERN = Pattern.compile("[A-Za-z0-9._-]{2,64}");
    private static final Set<String> ROLES = Set.of("TENANT_ADMIN", "READONLY");
    private static final String ROLE_ADMIN = "TENANT_ADMIN";
    private static final String TOKEN_PREFIX = "faq_";
    private static final SecureRandom RANDOM = new SecureRandom();

    private static final String SQL_LIST = "SELECT id, name, tenant_id, role, enabled, remark, created_at, updated_at "
            + "FROM admin_token WHERE deleted = 0 ORDER BY id";
    private static final String SQL_FIND = "SELECT id, name, tenant_id, role, enabled, remark, created_at, updated_at "
            + "FROM admin_token WHERE id = ? AND deleted = 0";
    private static final String SQL_INSERT =
            "INSERT INTO admin_token (name, token_hash, tenant_id, role, enabled, remark) VALUES (?, ?, ?, ?, ?, ?)";
    private static final String SQL_UPDATE =
            "UPDATE admin_token SET name = ?, role = ?, enabled = ?, remark = ? WHERE id = ? AND deleted = 0";
    private static final String SQL_DELETE = "UPDATE admin_token SET deleted = 1 WHERE id = ? AND deleted = 0";
    private static final String SQL_COUNT_ACTIVE_ADMIN =
            "SELECT COUNT(*) FROM admin_token WHERE deleted = 0 AND enabled = 1 AND role = ?";

    private final JdbcTemplate jdbcTemplate;
    private final AdminTokenStore store;
    private final TenantGuard tenantGuard;
    private final ApplicationEventPublisher eventPublisher;

    public AdminTokenService(
            JdbcTemplate jdbcTemplate,
            AdminTokenStore store,
            TenantGuard tenantGuard,
            ApplicationEventPublisher eventPublisher) {
        this.jdbcTemplate = jdbcTemplate;
        this.store = store;
        this.tenantGuard = tenantGuard;
        this.eventPublisher = eventPublisher;
    }

    public List<TokenView> list() {
        List<TokenView> views = new ArrayList<>();
        for (Map<String, Object> row : jdbcTemplate.queryForList(SQL_LIST)) {
            views.add(toView(row));
        }
        return views;
    }

    /**
     * 创建令牌。不传 token 时生成高熵随机串（{@code faq_} + 32 字节 Base64URL），
     * 只在返回值里出现这一次。
     */
    public IssuedToken create(CreateCommand command, String operator) {
        String name = requireName(command.name(), null);
        Long tenantId = command.tenantId();
        if (tenantId == null) {
            throw new BizException(ErrorCode.PARAM_INVALID, "tenantId 不能为空：管理端令牌必须绑定租户");
        }
        requireActiveTenant(tenantId);
        String role = normalizeRole(command.role());
        String rawToken = command.token() == null || command.token().isBlank()
                ? generateToken()
                : command.token().trim();
        if (rawToken.length() < 16) {
            throw new BizException(ErrorCode.PARAM_INVALID, "自定义令牌长度不能少于 16 位");
        }
        boolean enabled = command.enabled() == null || command.enabled();
        String hash = AdminTokenStore.sha256(rawToken);
        jdbcTemplate.update(SQL_INSERT, name, hash, tenantId, role, enabled, trimToNull(command.remark()));
        // 用摘要回查主键，比 LAST_INSERT_ID() 稳：JdbcTemplate 不保证两次操作落在同一条连接上
        Long id = jdbcTemplate.queryForObject(
                "SELECT id FROM admin_token WHERE token_hash = ? AND deleted = 0", Long.class, hash);
        store.invalidate();
        publish("TOKEN_CREATE", id, tenantId, "name=" + name + ", role=" + role + ", enabled=" + enabled, operator);
        log.info("平台端创建管理端令牌：id={}, name={}, tenantId={}, role={}, operator={}", id, name, tenantId, role, operator);
        return new IssuedToken(id, name, rawToken, tenantId, role);
    }

    /** 改名字 / 角色 / 启停 / 备注；token 本身不在这里改（轮换走 {@link #rotate}）。 */
    public TokenView update(Long id, UpdateCommand command, String operator) {
        Map<String, Object> current = requireRow(id);
        String name = command.name() == null ? string(current.get("name")) : requireName(command.name(), id);
        String role = command.role() == null ? string(current.get("role")) : normalizeRole(command.role());
        boolean enabled = command.enabled() == null ? toBoolean(current.get("enabled")) : command.enabled();
        String remark = command.remark() == null ? string(current.get("remark")) : trimToNull(command.remark());
        if (!enabled) {
            requireNotLastActiveAdmin(role, enabled);
        }
        jdbcTemplate.update(SQL_UPDATE, name, role, enabled, remark, id);
        store.invalidate();
        publish(
                "TOKEN_UPDATE",
                id,
                toLong(current.get("tenant_id")),
                "name=" + name + ", role=" + role + ", enabled=" + enabled,
                operator);
        log.info("平台端修改管理端令牌：id={}, name={}, role={}, enabled={}, operator={}", id, name, role, enabled, operator);
        return toView(requireRow(id));
    }

    /** 轮换：换一把新令牌，旧令牌立即失效（本实例）；返回新明文一次。 */
    public IssuedToken rotate(Long id, String operator) {
        Map<String, Object> current = requireRow(id);
        String rawToken = generateToken();
        jdbcTemplate.update(
                "UPDATE admin_token SET token_hash = ? WHERE id = ? AND deleted = 0",
                AdminTokenStore.sha256(rawToken),
                id);
        store.invalidate();
        publish(
                "TOKEN_UPDATE",
                id,
                toLong(current.get("tenant_id")),
                "name=" + string(current.get("name")) + ", token=rotated",
                operator);
        log.info("平台端轮换管理端令牌：id={}, name={}, operator={}", id, string(current.get("name")), operator);
        return new IssuedToken(
                id,
                string(current.get("name")),
                rawToken,
                toLong(current.get("tenant_id")),
                string(current.get("role")));
    }

    /** 软删：保留行便于审计追溯；名字可以再用（创建时按 deleted=0 判重）。 */
    public void delete(Long id, String operator) {
        Map<String, Object> current = requireRow(id);
        // 删除后必然不可用，所以这里固定按「不再启用」判断保护
        requireNotLastActiveAdmin(string(current.get("role")), false);
        int changed = jdbcTemplate.update(SQL_DELETE, id);
        if (changed == 0) {
            throw new BizException(ErrorCode.NOT_FOUND, "令牌不存在：" + id);
        }
        store.invalidate();
        publish("TOKEN_DELETE", id, toLong(current.get("tenant_id")), "name=" + string(current.get("name")), operator);
        log.info("平台端吊销管理端令牌：id={}, name={}, operator={}", id, string(current.get("name")), operator);
    }

    /**
     * 防呆：吊销/停用最后一个启用中的 TENANT_ADMIN 时拒绝。
     * 只读令牌不参与这条判断——它本来就写不了东西，留着也没法救场。
     */
    private void requireNotLastActiveAdmin(String role, boolean willBeEnabled) {
        if (willBeEnabled || !ROLE_ADMIN.equalsIgnoreCase(role)) {
            return;
        }
        Integer active = jdbcTemplate.queryForObject(SQL_COUNT_ACTIVE_ADMIN, Integer.class, ROLE_ADMIN);
        if (active != null && active <= 1) {
            throw new BizException(
                    ErrorCode.PARAM_INVALID, "这是最后一个启用中的 TENANT_ADMIN 令牌，吊销/停用会把管理台锁死；" + "请先创建并启用另一个管理令牌。");
        }
    }

    private Map<String, Object> requireRow(Long id) {
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(SQL_FIND, id);
        if (rows.isEmpty()) {
            throw new BizException(ErrorCode.NOT_FOUND, "令牌不存在：" + id);
        }
        return rows.get(0);
    }

    private String requireName(String raw, Long selfId) {
        String name = raw == null ? "" : raw.trim();
        if (!NAME_PATTERN.matcher(name).matches()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "令牌名只能包含字母、数字、点、下划线、中划线，长度 2-64");
        }
        List<Map<String, Object>> rows =
                jdbcTemplate.queryForList("SELECT id FROM admin_token WHERE name = ? AND deleted = 0", name);
        for (Map<String, Object> row : rows) {
            Long existingId = toLong(row.get("id"));
            if (selfId == null || !selfId.equals(existingId)) {
                throw new BizException(ErrorCode.PARAM_INVALID, "令牌名 " + name + " 已存在");
            }
        }
        return name;
    }

    private String normalizeRole(String raw) {
        if (raw == null || raw.isBlank()) {
            return ROLE_ADMIN;
        }
        String role = raw.trim().toUpperCase();
        if (!ROLES.contains(role)) {
            throw new BizException(ErrorCode.PARAM_INVALID, "role 只能是 TENANT_ADMIN 或 READONLY");
        }
        return role;
    }

    private void requireActiveTenant(Long tenantId) {
        if (tenantGuard != null) {
            tenantGuard.requireActive(tenantId);
        }
    }

    private void publish(String action, Long id, Long tenantId, String detail, String operator) {
        eventPublisher.publishEvent(new FaqAuditEvent(tenantId, action, "admin-token:" + id, detail, operator));
    }

    private static String generateToken() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return TOKEN_PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static TokenView toView(Map<String, Object> row) {
        return new TokenView(
                toLong(row.get("id")),
                string(row.get("name")),
                toLong(row.get("tenant_id")),
                string(row.get("role")),
                toBoolean(row.get("enabled")),
                string(row.get("remark")),
                toInstant(row.get("created_at")),
                toInstant(row.get("updated_at")));
    }

    private static String string(Object value) {
        return value == null ? null : value.toString();
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static Long toLong(Object value) {
        if (value instanceof Number number) {
            return number.longValue();
        }
        return value == null ? null : Long.valueOf(value.toString());
    }

    private static boolean toBoolean(Object value) {
        if (value instanceof Boolean bool) {
            return bool;
        }
        if (value instanceof Number number) {
            return number.intValue() != 0;
        }
        return value != null && Boolean.parseBoolean(value.toString());
    }

    private static Instant toInstant(Object value) {
        if (value instanceof Timestamp timestamp) {
            return timestamp.toInstant();
        }
        if (value instanceof LocalDateTime localDateTime) {
            return localDateTime.atZone(ZoneId.systemDefault()).toInstant();
        }
        if (value instanceof java.util.Date date) {
            return date.toInstant();
        }
        return null;
    }

    /** 当前请求的操作人：平台令牌名写在 TenantInfo.appId 位。 */
    public static String currentOperator() {
        TenantInfo info = TenantContext.get();
        return info == null || info.appId() == null ? "platform" : info.appId();
    }

    /**
     * @param id        令牌主键
     * @param name      令牌名，写进审计 operator
     * @param tenantId  绑定租户
     * @param role      TENANT_ADMIN / READONLY
     * @param enabled   是否启用
     * @param remark    备注
     * @param createdAt 创建时间
     * @param updatedAt 最后修改时间
     */
    public record TokenView(
            Long id,
            String name,
            Long tenantId,
            String role,
            boolean enabled,
            String remark,
            Instant createdAt,
            Instant updatedAt) {}

    /**
     * @param id      令牌主键
     * @param name    令牌名
     * @param token   明文令牌，只在此处返回一次
     * @param tenantId 绑定租户
     * @param role    角色
     */
    public record IssuedToken(Long id, String name, String token, Long tenantId, String role) {}

    /**
     * @param name     令牌名，2-64 位
     * @param token    自定义明文令牌；为空则自动生成
     * @param tenantId 绑定租户，必填
     * @param role     TENANT_ADMIN（默认）/ READONLY
     * @param enabled  是否立即启用，默认 true
     * @param remark   备注
     */
    public record CreateCommand(
            String name, String token, Long tenantId, String role, Boolean enabled, String remark) {}

    /**
     * @param name    新名字，null 不改
     * @param role    新角色，null 不改
     * @param enabled 启停，null 不改
     * @param remark  新备注，null 不改，空串表示清空
     */
    public record UpdateCommand(String name, String role, Boolean enabled, String remark) {}
}
