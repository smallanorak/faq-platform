package com.faqplatform.tenant.registry;

import com.faqplatform.core.exception.BizException;
import com.faqplatform.core.exception.ErrorCode;
import com.faqplatform.core.tenant.TenantGuard;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 基于 tenant 表的租户注册表，带本地短缓存。
 * <p>缓存窗口默认 60 秒：停用租户最多 60 秒后生效，避免每次请求多一次查库。
 * 需要立即生效时调用 {@link #invalidate(Long)}。</p>
 */
public class JdbcTenantRegistry implements TenantGuard {

    private static final Logger log = LoggerFactory.getLogger(JdbcTenantRegistry.class);

    private static final String SQL_TENANT =
            "SELECT code, status, max_faq, max_qps, expire_at FROM tenant WHERE id = ? AND deleted = 0";

    private static final String STATUS_ENABLED = "ENABLED";

    private final JdbcTemplate jdbcTemplate;
    private final Duration cacheTtl;
    private final Duration grace;
    private final Map<Long, Cached> cache = new ConcurrentHashMap<>();

    public JdbcTenantRegistry(JdbcTemplate jdbcTemplate) {
        this(jdbcTemplate, Duration.ofSeconds(60), Duration.ZERO);
    }

    public JdbcTenantRegistry(JdbcTemplate jdbcTemplate, Duration cacheTtl) {
        this(jdbcTemplate, cacheTtl, Duration.ZERO);
    }

    /**
     * @param grace 到期后的宽限期；宽限期内仍放行，超过才拒绝。付费降 FREE 由定时任务负责。
     */
    public JdbcTenantRegistry(JdbcTemplate jdbcTemplate, Duration cacheTtl, Duration grace) {
        this.jdbcTemplate = jdbcTemplate;
        this.cacheTtl = cacheTtl;
        this.grace = grace == null ? Duration.ZERO : grace;
    }

    @Override
    public TenantPolicy requireActive(Long tenantId) {
        if (tenantId == null) {
            throw new BizException(ErrorCode.TENANT_MISSING);
        }
        Cached cached = cache.get(tenantId);
        if (cached == null || cached.isExpired(Instant.now(), cacheTtl)) {
            cached = load(tenantId);
            cache.put(tenantId, cached);
        }
        if (!cached.exists()) {
            throw new BizException(ErrorCode.TENANT_MISSING, "租户不存在");
        }
        if (!STATUS_ENABLED.equalsIgnoreCase(cached.status())) {
            throw new BizException(ErrorCode.TENANT_DISABLED);
        }
        Instant now = Instant.now();
        if (cached.expireAt() != null && cached.expireAt().plus(grace).isBefore(now)) {
            throw new BizException(ErrorCode.TENANT_DISABLED, "租户已过期");
        }
        return cached.policy();
    }

    public void invalidate(Long tenantId) {
        if (tenantId != null) {
            cache.remove(tenantId);
        }
    }

    private Cached load(Long tenantId) {
        Instant loadedAt = Instant.now();
        try {
            return jdbcTemplate.query(
                    SQL_TENANT,
                    rs -> {
                        if (!rs.next()) {
                            return Cached.missing(loadedAt);
                        }
                        Timestamp expireAt = rs.getTimestamp("expire_at");
                        TenantPolicy policy = new TenantPolicy(
                                tenantId, rs.getString("code"), rs.getInt("max_faq"), rs.getInt("max_qps"));
                        return new Cached(
                                policy,
                                rs.getString("status"),
                                expireAt == null ? null : expireAt.toInstant(),
                                loadedAt);
                    },
                    tenantId);
        } catch (RuntimeException ex) {
            // 查库失败不缓存失败结果，直接拒绝，避免把不可用状态固化 60 秒
            log.error("[tenant={}] 读取租户信息失败，按租户不可用处理", tenantId, ex);
            throw new BizException(ErrorCode.TENANT_DISABLED, "租户信息不可用");
        }
    }

    /**
     * @param policy   租户策略，租户不存在时为 null
     * @param status   租户状态
     * @param expireAt 到期时间，空表示长期有效
     * @param loadedAt 加载时刻，用于计算缓存有效期
     */
    private record Cached(TenantPolicy policy, String status, Instant expireAt, Instant loadedAt) {

        static Cached missing(Instant loadedAt) {
            return new Cached(null, null, null, loadedAt);
        }

        boolean exists() {
            return policy != null;
        }

        boolean isExpired(Instant now, Duration ttl) {
            return loadedAt.plus(ttl).isBefore(now);
        }
    }
}
