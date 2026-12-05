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

    private static final String SQL_LIST =
            "SELECT id, code, name, status, max_faq, max_qps, daily_token_limit, expire_at "
                    + "FROM tenant WHERE deleted = 0 ORDER BY id";

    private static final String SQL_FIND =
            "SELECT id, code, name, status, max_faq, max_qps, daily_token_limit, expire_at "
                    + "FROM tenant WHERE id = ? AND deleted = 0";

    private static final String SQL_INSERT = "INSERT INTO tenant "
            + "(id, code, name, isolation, status, max_faq, max_qps, daily_token_limit) "
            + "VALUES (?, ?, ?, 'ROW', 'ENABLED', ?, ?, ?)";

    private static final String SQL_UPDATE_QUOTA =
            "UPDATE tenant SET max_faq = ?, max_qps = ?, daily_token_limit = ? " + "WHERE id = ? AND deleted = 0";

    private static final String SQL_UPDATE_STATUS = "UPDATE tenant SET status = ? WHERE id = ? AND deleted = 0";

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
                expireAt == null ? null : expireAt.toInstant());
    };

    private final JdbcTemplate jdbcTemplate;
    private final JdbcTenantRegistry registry;

    public TenantAdminService(JdbcTemplate jdbcTemplate, JdbcTenantRegistry registry) {
        this.jdbcTemplate = jdbcTemplate;
        this.registry = registry;
    }

    public List<TenantRow> list() {
        return jdbcTemplate.query(SQL_LIST, ROW_MAPPER);
    }

    /**
     * 开通租户。配额必须为正数；扣减到 0 会让租户一条 FAQ 都建不了。
     * 每日 token 额度传 0 表示不限，非 0 时按每日生成 token 合计限额。
     */
    public TenantRow create(String code, String name, int maxFaq, int maxQps, long dailyTokenLimit) {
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
        long id = SnowflakeIds.next();
        try {
            jdbcTemplate.update(SQL_INSERT, id, code.trim(), name.trim(), maxFaq, maxQps, dailyTokenLimit);
        } catch (DuplicateKeyException ex) {
            throw new BizException(ErrorCode.PARAM_INVALID, "租户编码已存在：" + code.trim());
        }
        log.info("[tenant={}] 平台端开通租户：code={}", id, code.trim());
        return find(id);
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

    /** 主动失效本地缓存：多实例部署时其他实例仍要等缓存 TTL 过期。 */
    public void invalidate(Long id) {
        if (registry != null) {
            registry.invalidate(id);
        }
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
     */
    public record TenantRow(
            @JsonSerialize(using = ToStringSerializer.class) Long id,
            String code,
            String name,
            String status,
            int maxFaq,
            int maxQps,
            long dailyTokenLimit,
            Instant expireAt) {}
}
