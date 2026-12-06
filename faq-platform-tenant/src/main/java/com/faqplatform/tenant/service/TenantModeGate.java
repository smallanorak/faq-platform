package com.faqplatform.tenant.service;

import com.faqplatform.core.tenant.GenerationGate;
import com.faqplatform.core.tenant.QuotaGate;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 接入模式闸门：把 {@code tenant.mode} 翻译成「能不能生成」。
 *
 * <p>模式语义（见方案 6.4）：{@code FAQ} 只走召回与兜底，{@code BOT} 未命中走生成，
 * {@code BOTH} 两套入口都开放。内核只依赖 {@link GenerationGate}，不认识模式字符串。</p>
 *
 * <p>每次问答都查库太重，这里做短 TTL 的进程内缓存；门户改模式时由
 * {@link TenantAdminService#updateMode} 主动失效，多实例下最长等一个 TTL。</p>
 */
public class TenantModeGate implements GenerationGate {

    private static final Logger log = LoggerFactory.getLogger(TenantModeGate.class);

    public static final String FAQ = "FAQ";
    public static final String BOT = "BOT";
    public static final String BOTH = "BOTH";

    private static final String SQL_MODE = "SELECT mode FROM tenant WHERE id = ? AND deleted = 0";

    /** 未取到模式（租户不存在/查询失败）时的保守值：沿用原有生成能力，避免故障扩面。 */
    private static final String UNKNOWN = "UNKNOWN";

    private final JdbcTemplate jdbcTemplate;
    private final long ttlMillis;
    private final QuotaGate quotaGate;
    private final Map<Long, CachedMode> cache = new ConcurrentHashMap<>();

    public TenantModeGate(JdbcTemplate jdbcTemplate, Duration ttl) {
        this(jdbcTemplate, ttl, null);
    }

    public TenantModeGate(JdbcTemplate jdbcTemplate, Duration ttl, QuotaGate quotaGate) {
        this.jdbcTemplate = jdbcTemplate;
        this.ttlMillis = Math.max(0L, ttl.toMillis());
        this.quotaGate = quotaGate;
    }

    @Override
    public boolean allowGeneration(Long tenantId) {
        if (tenantId == null) {
            return true;
        }
        String mode = modeOf(tenantId);
        if (FAQ.equals(mode)) {
            return false;
        }
        return quotaAllows(tenantId);
    }

    /** 额度闸门取数失败一律放行：计费库故障不应扩大成大面积兜底。 */
    private boolean quotaAllows(Long tenantId) {
        if (quotaGate == null) {
            return true;
        }
        try {
            return quotaGate.allowGeneration(tenantId);
        } catch (RuntimeException ex) {
            log.warn("[tenant={}] 读取计费额度失败，本次按允许生成处理", tenantId, ex);
            return true;
        }
    }

    /** 当前生效模式；取不到时返回 {@link #UNKNOWN}。 */
    public String modeOf(long tenantId) {
        long now = System.currentTimeMillis();
        CachedMode cached = cache.get(tenantId);
        if (cached != null && cached.expiresAt() > now) {
            return cached.mode();
        }
        String mode = load(tenantId);
        if (ttlMillis > 0) {
            cache.put(tenantId, new CachedMode(mode, now + ttlMillis));
        }
        return mode;
    }

    /** 门户切换模式后立即失效，不必等 TTL。 */
    public void invalidate(long tenantId) {
        cache.remove(tenantId);
    }

    private String load(long tenantId) {
        try {
            List<String> rows = jdbcTemplate.query(SQL_MODE, (rs, rowNum) -> rs.getString(1), tenantId);
            if (rows.isEmpty() || rows.get(0) == null) {
                return UNKNOWN;
            }
            String mode = rows.get(0).trim().toUpperCase();
            return mode.isEmpty() ? UNKNOWN : mode;
        } catch (RuntimeException ex) {
            log.warn("[tenant={}] 读取接入模式失败，本次按允许生成处理", tenantId, ex);
            return UNKNOWN;
        }
    }

    private record CachedMode(String mode, long expiresAt) {}
}
