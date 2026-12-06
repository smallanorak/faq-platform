package com.faqplatform.filter.sensitive;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 敏感词库读取：平台模板（tenant_id=0）+ 租户词，排除租户白名单（action=ALLOW）与停用词。
 *
 * <p>词量在千级，直接全量读进内存做包含匹配；每个租户一份短 TTL 缓存，
 * 门户增删改后主动失效本机缓存，多实例最迟一个 TTL 生效。</p>
 */
public class JdbcSensitiveWordStore implements SensitiveWordStore {

    private static final Logger log = LoggerFactory.getLogger(JdbcSensitiveWordStore.class);

    private static final String SQL_EFFECTIVE = "SELECT word, category, action FROM sensitive_word "
            + "WHERE deleted = 0 AND enabled = 1 AND (tenant_id = 0 OR tenant_id = ?) "
            + "ORDER BY id";

    private final JdbcTemplate jdbc;

    private final Duration cacheTtl;

    private final Map<Long, Cached> cache = new ConcurrentHashMap<>();

    public JdbcSensitiveWordStore(JdbcTemplate jdbc, Duration cacheTtl) {
        this.jdbc = jdbc;
        this.cacheTtl = cacheTtl;
    }

    @Override
    public List<SensitiveWordEntry> effective(Long tenantId) {
        long key = tenantId == null ? 0L : tenantId;
        Cached cached = cache.get(key);
        Instant now = Instant.now();
        if (cached != null && cached.expiresAt().isAfter(now)) {
            return cached.words();
        }
        List<SensitiveWordEntry> loaded = load(key);
        cache.put(key, new Cached(now.plus(cacheTtl), loaded));
        return loaded;
    }

    /** 租户自己的词变更时清该租户；平台模板变更时传 null 清全部。 */
    public void invalidate(Long tenantId) {
        if (tenantId == null) {
            cache.clear();
        } else {
            cache.remove(tenantId);
        }
    }

    private List<SensitiveWordEntry> load(long tenantId) {
        List<Map<String, Object>> rows;
        try {
            rows = jdbc.queryForList(SQL_EFFECTIVE, tenantId);
        } catch (RuntimeException ex) {
            // 表不可用（未迁移）时按空词库处理，保持旧行为不误杀
            log.debug("读取敏感词库失败，本租户按空词库处理：tenantId={}", tenantId, ex);
            return List.of();
        }
        List<String> whitelist = new ArrayList<>();
        List<SensitiveWordEntry> effective = new ArrayList<>();
        for (Map<String, Object> row : rows) {
            String word =
                    row.get("word") == null ? null : normalize(row.get("word").toString());
            if (word == null || word.isEmpty()) {
                continue;
            }
            String category = row.get("category") == null
                    ? "ILLEGAL"
                    : row.get("category").toString();
            String action =
                    row.get("action") == null ? "BLOCK" : row.get("action").toString();
            if ("ALLOW".equals(action)) {
                whitelist.add(word);
            } else {
                effective.add(new SensitiveWordEntry(word, category, action));
            }
        }
        if (whitelist.isEmpty()) {
            return List.copyOf(effective);
        }
        return effective.stream()
                .filter(entry -> whitelist.stream()
                        .noneMatch(white ->
                                white.contains(entry.word()) || entry.word().contains(white)))
                .toList();
    }

    static String normalize(String raw) {
        return raw == null ? null : raw.trim().toLowerCase(Locale.ROOT);
    }

    private record Cached(Instant expiresAt, List<SensitiveWordEntry> words) {}
}
