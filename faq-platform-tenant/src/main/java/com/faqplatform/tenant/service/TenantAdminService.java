package com.faqplatform.tenant.service;

import com.faqplatform.core.exception.BizException;
import com.faqplatform.core.exception.ErrorCode;
import com.faqplatform.core.id.SnowflakeIds;
import com.faqplatform.tenant.registry.JdbcTenantRegistry;
import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import com.fasterxml.jackson.databind.ser.std.ToStringSerializer;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

/**
 * 平台端租户治理：开通、改配额、启停、失效缓存。
 * <p>只服务于平台令牌（{@code /api/v1/platform/**}），不参与租户侧业务。
 * 新租户 ID 由雪花生成后显式插入，避免自增 ID 在多实例写入时互相踩号。</p>
 */
public class TenantAdminService {

    private static final Logger log = LoggerFactory.getLogger(TenantAdminService.class);

    /** 自助注册开通：门户注册时写入。 */
    public static final String SOURCE_SELF = "SELF";
    /** 邀请开通：平台代客户建账，但仍允许客户自己登录维护。 */
    public static final String SOURCE_INVITE = "INVITE";
    /** 平台开通：平台令牌直接建账，或验收造数。 */
    public static final String SOURCE_PLATFORM = "PLATFORM";
    /** 演示账套：只读体验，只由迁移写入。 */
    public static final String SOURCE_DEMO = "DEMO";

    private static final List<String> SOURCES =
            List.of(SOURCE_SELF, SOURCE_INVITE, SOURCE_PLATFORM, SOURCE_DEMO);

    private static final String SQL_LIST =
            "SELECT id, code, name, status, max_faq, max_qps, daily_token_limit, expire_at, source "
                    + "FROM tenant WHERE deleted = 0 ORDER BY id";

    private static final String SQL_LIST_BY_SOURCE =
            "SELECT id, code, name, status, max_faq, max_qps, daily_token_limit, expire_at, source "
                    + "FROM tenant WHERE deleted = 0 AND source = ? ORDER BY id";

    private static final String SQL_FIND =
            "SELECT id, code, name, status, max_faq, max_qps, daily_token_limit, expire_at, source "
                    + "FROM tenant WHERE id = ? AND deleted = 0";

    private static final String SQL_INSERT = "INSERT INTO tenant "
            + "(id, code, name, isolation, status, max_faq, max_qps, daily_token_limit, source) "
            + "VALUES (?, ?, ?, 'ROW', 'ENABLED', ?, ?, ?, ?)";

    /** 自助注册开通：多带接入模式、套餐、归属账号与试用到期；来源固定 SELF。 */
    private static final String SQL_INSERT_SELF_SERVICE = "INSERT INTO tenant "
            + "(id, code, name, isolation, status, mode, plan_code, owner_user_id, trial_ends_at, "
            + "max_faq, max_qps, daily_token_limit, onboarded, source) "
            + "VALUES (?, ?, ?, 'ROW', 'ENABLED', ?, ?, ?, ?, ?, ?, 0, 0, 'SELF')";

    private static final String SQL_UPDATE_QUOTA =
            "UPDATE tenant SET max_faq = ?, max_qps = ?, daily_token_limit = ? " + "WHERE id = ? AND deleted = 0";

    private static final String SQL_UPDATE_STATUS = "UPDATE tenant SET status = ? WHERE id = ? AND deleted = 0";

    private static final String SQL_FIND_BY_OWNER = "SELECT id, code, name, mode, plan_code, status, trial_ends_at, "
            + "expire_at, max_faq, max_qps, onboarded, source FROM tenant "
            + "WHERE owner_user_id = ? AND deleted = 0 ORDER BY id LIMIT 1";

    private static final String SQL_FIND_SELF_SERVICE = "SELECT id, code, name, mode, plan_code, status, "
            + "trial_ends_at, expire_at, max_faq, max_qps, onboarded, source FROM tenant WHERE id = ? AND deleted = 0";

    private static final RowMapper<SelfServiceTenant> SELF_SERVICE_MAPPER = (rs, rowNum) -> {
        Timestamp trialEndsAt = rs.getTimestamp("trial_ends_at");
        Timestamp expireAt = rs.getTimestamp("expire_at");
        return new SelfServiceTenant(
                rs.getLong("id"),
                rs.getString("code"),
                rs.getString("name"),
                rs.getString("mode"),
                rs.getString("plan_code"),
                rs.getString("status"),
                trialEndsAt == null ? null : trialEndsAt.toInstant(),
                expireAt == null ? null : expireAt.toInstant(),
                rs.getInt("max_faq"),
                rs.getInt("max_qps"),
                rs.getBoolean("onboarded"),
                rs.getString("source"));
    };

    private static final RowMapper<TenantRow> ROW_MAPPER = (rs, rowNum) -> {
        Timestamp expireAt = rs.getTimestamp("expire_at");
        return new TenantRow(
                rs.getLong("id"),
                rs.getString("code"),
                rs.getString("name"),
                rs.getString("status"),
                rs.getInt("max_faq"),
                rs.getInt("max_qps"),
                rs.getLong("daily_token_limit"),
                expireAt == null ? null : expireAt.toInstant(),
                rs.getString("source"));
    };

    private final JdbcTemplate jdbcTemplate;
    private final JdbcTenantRegistry registry;
    /** 可选：改了接入模式就顺手失效闸门缓存，避免门户切完还要等一个 TTL。 */
    private final TenantModeGate modeGate;

    public TenantAdminService(JdbcTemplate jdbcTemplate, JdbcTenantRegistry registry) {
        this(jdbcTemplate, registry, null);
    }

    public TenantAdminService(JdbcTemplate jdbcTemplate, JdbcTenantRegistry registry, TenantModeGate modeGate) {
        this.jdbcTemplate = jdbcTemplate;
        this.registry = registry;
        this.modeGate = modeGate;
    }

    public List<TenantRow> list() {
        return jdbcTemplate.query(SQL_LIST, ROW_MAPPER);
    }

    /**
     * 按来源筛选租户。来源为空表示不过滤；传入未知来源直接拒绝，
     * 避免把拼错的来源当成"没有租户"而误判线上没有外部用户。
     */
    public List<TenantRow> list(String source) {
        if (source == null || source.isBlank()) {
            return list();
        }
        return jdbcTemplate.query(SQL_LIST_BY_SOURCE, ROW_MAPPER, normalizeSource(source));
    }

    /**
     * 开通租户。配额必须为正数；扣减到 0 会让租户一条 FAQ 都建不了。
     * 每日 token 额度传 0 表示不限，非 0 时按每日生成 token 合计限额。
     */
    public TenantRow create(String code, String name, int maxFaq, int maxQps, long dailyTokenLimit) {
        return create(code, name, maxFaq, maxQps, dailyTokenLimit, SOURCE_PLATFORM);
    }

    /**
     * 平台端开通租户并显式指定来源：默认 PLATFORM，代客户邀请开通时传 INVITE。
     * DEMO 只由演示账套迁移写入，不接受接口创建，避免后台随手造出第二个只读账套。
     */
    public TenantRow create(
            String code, String name, int maxFaq, int maxQps, long dailyTokenLimit, String source) {
        if (code == null || code.isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "code 不能为空");
        }
        if (name == null || name.isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "name 不能为空");
        }
        if (maxFaq <= 0 || maxQps <= 0) {
            throw new BizException(ErrorCode.PARAM_INVALID, "maxFaq / maxQps 必须大于 0");
        }
        if (dailyTokenLimit < 0) {
            throw new BizException(ErrorCode.PARAM_INVALID, "dailyTokenLimit 不能为负数");
        }
        String normalizedSource = normalizeSource(source);
        if (SOURCE_DEMO.equals(normalizedSource)) {
            throw new BizException(ErrorCode.PARAM_INVALID, "演示账套只由迁移写入，不能通过接口开通");
        }
        long id = SnowflakeIds.next();
        try {
            jdbcTemplate.update(
                    SQL_INSERT, id, code.trim(), name.trim(), maxFaq, maxQps, dailyTokenLimit, normalizedSource);
        } catch (DuplicateKeyException ex) {
            throw new BizException(ErrorCode.PARAM_INVALID, "租户编码已存在：" + code.trim());
        }
        log.info("[tenant={}] 平台端开通租户：code={} source={}", id, code.trim(), normalizedSource);
        return find(id);
    }

    /**
     * 自助注册开通租户：由门户在注册事务里调用，不经过平台令牌。
     *
     * <p>与平台端 {@link #create} 的差别只在多写模式、套餐、归属账号与试用到期；
     * 配额仍走同一套校验，避免"自助注册绕过配额下限"的口子。</p>
     *
     * @return 新租户 ID
     */
    public Long createSelfService(
            String code,
            String name,
            String mode,
            String planCode,
            long ownerUserId,
            Instant trialEndsAt,
            int maxFaq,
            int maxQps) {
        if (code == null || code.isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "code 不能为空");
        }
        if (name == null || name.isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "name 不能为空");
        }
        if (maxFaq <= 0 || maxQps <= 0) {
            throw new BizException(ErrorCode.PARAM_INVALID, "maxFaq / maxQps 必须大于 0");
        }
        String normalizedMode = mode == null || mode.isBlank() ? "FAQ" : mode.trim();
        if (!List.of("FAQ", "BOT", "BOTH").contains(normalizedMode)) {
            throw new BizException(ErrorCode.PARAM_INVALID, "接入模式只能是 FAQ / BOT / BOTH");
        }
        long id = SnowflakeIds.next();
        try {
            jdbcTemplate.update(
                    SQL_INSERT_SELF_SERVICE,
                    id,
                    code.trim(),
                    name.trim(),
                    normalizedMode,
                    planCode,
                    ownerUserId,
                    trialEndsAt == null ? null : Timestamp.from(trialEndsAt),
                    maxFaq,
                    maxQps);
        } catch (DuplicateKeyException ex) {
            throw new BizException(ErrorCode.PARAM_INVALID, "租户编码已存在：" + code.trim());
        }
        log.info("[tenant={}] 自助注册开通租户：code={} mode={} owner={}", id, code.trim(), normalizedMode, ownerUserId);
        return id;
    }

    public TenantRow updateQuota(Long id, int maxFaq, int maxQps, long dailyTokenLimit) {
        if (maxFaq <= 0 || maxQps <= 0) {
            throw new BizException(ErrorCode.PARAM_INVALID, "maxFaq / maxQps 必须大于 0");
        }
        if (dailyTokenLimit < 0) {
            throw new BizException(ErrorCode.PARAM_INVALID, "dailyTokenLimit 不能为负数");
        }
        int updated = jdbcTemplate.update(SQL_UPDATE_QUOTA, maxFaq, maxQps, dailyTokenLimit, id);
        if (updated == 0) {
            throw new BizException(ErrorCode.TENANT_MISSING, "租户不存在：" + id);
        }
        invalidate(id);
        return find(id);
    }

    /**
     * 启停租户。停用后由租户守卫在缓存过期（或本次主动失效）后拦截请求。
     */
    public TenantRow updateStatus(Long id, boolean enabled) {
        String status = enabled ? "ENABLED" : "DISABLED";
        int updated = jdbcTemplate.update(SQL_UPDATE_STATUS, status, id);
        if (updated == 0) {
            throw new BizException(ErrorCode.TENANT_MISSING, "租户不存在：" + id);
        }
        invalidate(id);
        log.info("[tenant={}] 平台端变更租户状态：{}", id, status);
        return find(id);
    }

    /** 门户按归属账号查租户：P0 一人一租户，取最早的一条。 */
    public java.util.Optional<SelfServiceTenant> findByOwner(long ownerUserId) {
        List<SelfServiceTenant> rows = jdbcTemplate.query(SQL_FIND_BY_OWNER, SELF_SERVICE_MAPPER, ownerUserId);
        return rows.stream().findFirst();
    }

    /** 门户按会话里的租户 ID 查（成员在自己租户下也走这里，不再依赖 owner）。 */
    public java.util.Optional<SelfServiceTenant> findSelfService(long id) {
        List<SelfServiceTenant> rows = jdbcTemplate.query(SQL_FIND_SELF_SERVICE, SELF_SERVICE_MAPPER, id);
        return rows.stream().findFirst();
    }

    /** 引导向导第一步：切接入模式。 */
    public void updateMode(Long id, String mode) {
        if (mode == null || !List.of("FAQ", "BOT", "BOTH").contains(mode.trim())) {
            throw new BizException(ErrorCode.PARAM_INVALID, "接入模式只能是 FAQ / BOT / BOTH");
        }
        int updated = jdbcTemplate.update("UPDATE tenant SET mode = ? WHERE id = ? AND deleted = 0", mode.trim(), id);
        if (updated == 0) {
            throw new BizException(ErrorCode.TENANT_MISSING, "租户不存在：" + id);
        }
        invalidate(id);
        if (modeGate != null) {
            modeGate.invalidate(id);
        }
    }

    /** 引导向导完成标记，只影响门户的提示，不影响鉴权。 */
    public void markOnboarded(Long id) {
        jdbcTemplate.update("UPDATE tenant SET onboarded = 1 WHERE id = ? AND deleted = 0", id);
    }

    /**
     * @param id         租户 ID
     * @param code       租户编码
     * @param name       租户名称
     * @param mode       接入模式 FAQ/BOT/BOTH
     * @param planCode   套餐编码
     * @param status     ENABLED/DISABLED
     * @param trialEndsAt 试用到期
     * @param expireAt   正式到期
     * @param maxFaq     FAQ 上限
     * @param maxQps     QPS 上限
     * @param onboarded  引导是否完成
     * @param source     租户来源 SELF/INVITE/PLATFORM/DEMO
     */
    public record SelfServiceTenant(
            @JsonSerialize(using = ToStringSerializer.class) Long id,
            String code,
            String name,
            String mode,
            String planCode,
            String status,
            Instant trialEndsAt,
            Instant expireAt,
            int maxFaq,
            int maxQps,
            boolean onboarded,
            String source) {}

    /**
     * 改来源：把内部造数租户从 SELF 拨回 PLATFORM，或把代客建账的标成 INVITE。
     * 只改标记不改配额，也不动门户侧会话；演示账套不允许被改走，避免把只读账套变成可写。
     */
    public TenantRow updateSource(Long id, String source) {
        String normalized = normalizeSource(source);
        Integer existing = jdbcTemplate.query(
                "SELECT 1 FROM tenant WHERE id = ? AND deleted = 0", rs -> rs.next() ? 1 : null, id);
        if (existing == null) {
            throw new BizException(ErrorCode.TENANT_MISSING, "租户不存在：" + id);
        }
        if (SOURCE_DEMO.equals(normalized)) {
            throw new BizException(ErrorCode.PARAM_INVALID, "演示账套的来源不能手工改成 DEMO");
        }
        int updated = jdbcTemplate.update("UPDATE tenant SET source = ? WHERE id = ? AND deleted = 0", normalized, id);
        if (updated == 0) {
            throw new BizException(ErrorCode.TENANT_MISSING, "租户不存在：" + id);
        }
        log.info("[tenant={}] 平台端变更租户来源：{}", id, normalized);
        return find(id);
    }

    /** 主动失效本地缓存：多实例部署时其他实例仍要等缓存 TTL 过期。 */
    public void invalidate(Long id) {
        if (registry != null) {
            registry.invalidate(id);
        }
    }

    /** 来源归一化：统一大写，未知来源按参数错误拒绝，不做静默兜底。 */
    private static String normalizeSource(String source) {
        String value = source == null ? "" : source.trim().toUpperCase();
        if (!SOURCES.contains(value)) {
            throw new BizException(ErrorCode.PARAM_INVALID, "来源只能是 SELF / INVITE / PLATFORM / DEMO");
        }
        return value;
    }

    private TenantRow find(Long id) {
        List<TenantRow> rows = jdbcTemplate.query(SQL_FIND, ROW_MAPPER, id);
        if (rows.isEmpty()) {
            throw new BizException(ErrorCode.TENANT_MISSING, "租户不存在：" + id);
        }
        return rows.get(0);
    }

    /**
     * @param id        租户 ID。JSON 里序列化为字符串：新租户 ID 是雪花（19 位），
     *                  超出 JavaScript {@code Number.MAX_SAFE_INTEGER}，按数字下发会被前端
     *                  静默舍入成另一个 ID，后续 PUT/DELETE 全部打到不存在的租户上
     * @param code      租户编码
     * @param name      租户名称
     * @param status    ENABLED / DISABLED
     * @param maxFaq    FAQ 条数上限
     * @param maxQps    每秒请求上限
     * @param dailyTokenLimit 每日生成 token 额度，0 表示不限
     * @param expireAt  到期时间，空表示长期有效
     * @param source    租户来源 SELF/INVITE/PLATFORM/DEMO
     */
    public record TenantRow(
            @JsonSerialize(using = ToStringSerializer.class) Long id,
            String code,
            String name,
            String status,
            int maxFaq,
            int maxQps,
            long dailyTokenLimit,
            Instant expireAt,
            String source) {}
}
