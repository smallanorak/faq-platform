package com.faqplatform.tenant.registry;

import com.faqplatform.core.exception.BizException;
import com.faqplatform.core.exception.ErrorCode;
import com.faqplatform.core.spi.SystemPromptStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 租户级系统提示词，落 {@code tenant.llm_system_prompt}，带本地短缓存。
 *
 * <p>缓存与租户注册表同一口径（默认 60 秒）：每次生成都查库没必要，多实例下修改
 * 最多一个缓存周期后全量生效。保存时清掉本机缓存，单实例场景立即读得到新值。</p>
 *
 * <p>读取失败返回 null 而不是抛错：提示词只影响生成口径，不能让它拖垮一次问答。
 * 写入失败才抛错，由管理端把失败原因交给调用方。</p>
 */
public class JdbcSystemPromptStore implements SystemPromptStore {

    private static final Logger log = LoggerFactory.getLogger(JdbcSystemPromptStore.class);

    private static final String SQL_SELECT =
            "SELECT llm_system_prompt FROM tenant WHERE id = ? AND deleted = 0";

    private static final String SQL_UPDATE =
            "UPDATE tenant SET llm_system_prompt = ? WHERE id = ? AND deleted = 0";

    private static final int MAX_LENGTH = 1000;

    private final JdbcTemplate jdbcTemplate;
    private final Duration cacheTtl;
    private final Map<Long, Cached> cache = new ConcurrentHashMap<>();

    public JdbcSystemPromptStore(JdbcTemplate jdbcTemplate) {
        this(jdbcTemplate, Duration.ofSeconds(60));
    }

    public JdbcSystemPromptStore(JdbcTemplate jdbcTemplate, Duration cacheTtl) {
        this.jdbcTemplate = jdbcTemplate;
        this.cacheTtl = cacheTtl;
    }

    @Override
    public String promptFor(Long tenantId) {
        if (tenantId == null) {
            return null;
        }
        Cached cached = cache.get(tenantId);
        if (cached == null || cached.isExpired(Instant.now(), cacheTtl)) {
            cached = load(tenantId);
            cache.put(tenantId, cached);
        }
        return cached.prompt();
    }

    @Override
    public void save(Long tenantId, String prompt) {
        if (tenantId == null) {
            throw new BizException(ErrorCode.TENANT_MISSING);
        }
        String normalized = prompt == null || prompt.isBlank() ? null : prompt.trim();
        if (normalized != null && normalized.length() > MAX_LENGTH) {
            throw new BizException(ErrorCode.PARAM_INVALID, "系统提示词不能超过 " + MAX_LENGTH + " 字");
        }
        int updated = jdbcTemplate.update(SQL_UPDATE, normalized, tenantId);
        if (updated == 0) {
            throw new BizException(ErrorCode.NOT_FOUND, "租户不存在");
        }
        cache.remove(tenantId);
    }

    private Cached load(Long tenantId) {
        try {
            String prompt = jdbcTemplate.query(SQL_SELECT, rs -> rs.next() ? rs.getString(1) : null, tenantId);
            return new Cached(prompt == null || prompt.isBlank() ? null : prompt, Instant.now());
        } catch (RuntimeException ex) {
            // 查询失败时不缓存，下一次重新尝试，避免把一次抖动固化成 60 秒的「没有提示词」
            log.warn("[tenant={}] 读取系统提示词失败：{}", tenantId, ex.getMessage());
            return new Cached(null, Instant.EPOCH);
        }
    }

    /**
     * @param prompt   提示词，空表示租户未配置
     * @param loadedAt 加载时刻；失败时置为 EPOCH，下一次直接重试
     */
    private record Cached(String prompt, Instant loadedAt) {

        boolean isExpired(Instant now, Duration ttl) {
            return loadedAt.plus(ttl).isBefore(now);
        }
    }
}
