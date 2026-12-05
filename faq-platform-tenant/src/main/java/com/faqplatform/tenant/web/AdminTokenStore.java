package com.faqplatform.tenant.web;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.ApplicationListener;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 管理端令牌的数据库来源，带本地缓存与 yml 兜底。
 *
 * <p>三个设计点：</p>
 * <ol>
 *   <li><b>DB 为准</b>：表可用时只认表。这样「平台端吊销某个令牌」不会被 yml 里的同名旧令牌复活。
 *       表里查不到就是无效，不再回落配置。</li>
 *   <li><b>表不可用才兜底</b>：迁移还没跑、数据库临时连不上时回落 {@code faq.admin.tokens}，
 *       否则一次没跑迁移就会把所有人锁在管理台外面。兜底期 30 秒内不再重试，避免每个请求都抛异常。</li>
 *   <li><b>yml 当种子</b>：启动完成后把配置里的令牌补进表（只补缺失的同名记录），
 *       已有记录一律不动，不覆盖线上做过的启停与删除。</li>
 * </ol>
 *
 * <p>缓存存的是「令牌摘要 → 身份」，不存明文；判定时对请求令牌做同样摘要再查。
 * 单实例内吊销立即生效（{@link #invalidate()}），多实例最多延迟一个 TTL。</p>
 */
public class AdminTokenStore implements AdminTokenResolver, ApplicationListener<ApplicationReadyEvent> {

    private static final Logger log = LoggerFactory.getLogger(AdminTokenStore.class);

    private static final String SQL_ACTIVE =
            "SELECT name, token_hash, tenant_id, role FROM admin_token WHERE deleted = 0 AND enabled = 1";

    private static final String SQL_COUNT_BY_NAME = "SELECT COUNT(*) FROM admin_token WHERE name = ? AND deleted = 0";

    private static final String SQL_REVIVE_BY_NAME =
            "UPDATE admin_token SET deleted = 0, enabled = 1, token_hash = ?, tenant_id = ?, role = ?, "
                    + "remark = ? WHERE name = ? AND deleted = 1";

    private static final String SQL_INSERT_SEED =
            "INSERT INTO admin_token (name, token_hash, tenant_id, role, remark) VALUES (?, ?, ?, ?, ?)";

    /** 表不可用后的退避窗口：窗口内直接走 yml，不再打数据库。 */
    private static final long DB_RETRY_BACKOFF_MILLIS = 30_000L;

    private final JdbcTemplate jdbcTemplate;
    private final AdminProperties properties;
    private final Duration cacheTtl;

    private volatile Map<String, AdminProperties.AdminToken> byHash;
    private volatile Instant loadedAt = Instant.EPOCH;
    private volatile long dbUnavailableUntil;

    public AdminTokenStore(JdbcTemplate jdbcTemplate, AdminProperties properties) {
        this(jdbcTemplate, properties, Duration.ofSeconds(60));
    }

    public AdminTokenStore(JdbcTemplate jdbcTemplate, AdminProperties properties, Duration cacheTtl) {
        this.jdbcTemplate = jdbcTemplate;
        this.properties = properties;
        this.cacheTtl = cacheTtl;
    }

    @Override
    public Optional<AdminProperties.AdminToken> find(String rawToken) {
        if (rawToken == null || rawToken.isBlank()) {
            return Optional.empty();
        }
        String trimmed = rawToken.trim();
        Map<String, AdminProperties.AdminToken> snapshot = snapshot();
        if (snapshot == null) {
            return properties.find(trimmed);
        }
        return Optional.ofNullable(snapshot.get(sha256(trimmed)));
    }

    /** 令牌增删改后调用：本实例立即生效；多实例靠 TTL。 */
    public void invalidate() {
        synchronized (this) {
            byHash = null;
            loadedAt = Instant.EPOCH;
        }
    }

    /** 当前是否在用表（false 表示在 yml 兜底）。 */
    public boolean usingDatabase() {
        return byHash != null;
    }

    /**
     * 把配置里的令牌补进表。只补表里没有的同名记录，已有的一律跳过。
     *
     * @return 新写入的条数
     */
    public int seed() {
        List<AdminProperties.AdminToken> seeds = properties.tokens();
        if (seeds == null || seeds.isEmpty()) {
            return 0;
        }
        int inserted = 0;
        for (int i = 0; i < seeds.size(); i++) {
            AdminProperties.AdminToken token = seeds.get(i);
            if (token == null || token.token() == null || token.token().isBlank()) {
                continue;
            }
            String name = token.name() == null || token.name().isBlank()
                    ? "seed-" + (i + 1)
                    : token.name().trim();
            Integer exists = jdbcTemplate.queryForObject(SQL_COUNT_BY_NAME, Integer.class, name);
            if (exists != null && exists > 0) {
                continue;
            }
            String hash = sha256(token.token().trim());
            Long tenantId = token.tenantId();
            String role = token.role() == null || token.role().isBlank() ? "TENANT_ADMIN" : token.role();
            // 同名行已被吊销时按配置"复活"：配置里还留着它，说明运维认为它应当有效。
            // 这条路径也是「误删最后一个令牌把管理台锁死」的恢复方式。
            int revived = jdbcTemplate.update(
                    SQL_REVIVE_BY_NAME, hash, tenantId, role, "revived from faq.admin.tokens", name);
            if (revived == 0) {
                jdbcTemplate.update(SQL_INSERT_SEED, name, hash, tenantId, role, "seeded from faq.admin.tokens");
                log.info("令牌种子写入 admin_token：name={}, tenantId={}, role={}", name, tenantId, role);
            } else {
                log.warn("配置里的令牌把已吊销的同名记录重新启用：name={}, tenantId={}", name, tenantId);
            }
            inserted++;
        }
        if (inserted > 0) {
            invalidate();
        }
        return inserted;
    }

    /**
     * 启动完成后再种子化：此时 Flyway 已经跑完，表一定存在（如果这个版本有该表的话）。
     * 失败只告警，不阻断启动——最坏情况是继续用 yml 里的令牌。
     */
    @Override
    public void onApplicationEvent(ApplicationReadyEvent event) {
        try {
            seed();
            reload();
        } catch (RuntimeException ex) {
            log.warn("初始化 admin_token 失败，管理端暂时使用 faq.admin.tokens 配置（{}）", ex.getMessage());
        }
    }

    private Map<String, AdminProperties.AdminToken> snapshot() {
        Map<String, AdminProperties.AdminToken> current = byHash;
        if (current != null && loadedAt.plus(cacheTtl).isAfter(Instant.now())) {
            return current;
        }
        synchronized (this) {
            if (byHash != null && loadedAt.plus(cacheTtl).isAfter(Instant.now())) {
                return byHash;
            }
            return reload();
        }
    }

    /** @return 令牌摘要索引；null 表示表不可用，调用方应回落 yml */
    private Map<String, AdminProperties.AdminToken> reload() {
        long now = System.currentTimeMillis();
        if (now < dbUnavailableUntil) {
            return null;
        }
        try {
            Map<String, AdminProperties.AdminToken> loaded = new HashMap<>();
            jdbcTemplate.query(SQL_ACTIVE, rs -> {
                Long tenantId = rs.getObject("tenant_id") == null ? null : rs.getLong("tenant_id");
                // token 位放的是摘要而不是明文：这个对象只用于读 tenantId/role/name，不要再拿 token() 做比对
                loaded.put(
                        rs.getString("token_hash"),
                        new AdminProperties.AdminToken(
                                rs.getString("token_hash"), tenantId, rs.getString("role"), rs.getString("name")));
            });
            byHash = Map.copyOf(loaded);
            loadedAt = Instant.now();
            dbUnavailableUntil = 0L;
            return byHash;
        } catch (RuntimeException ex) {
            if (dbUnavailableUntil == 0L) {
                log.warn(
                        "读取 admin_token 失败，{} 秒内回落到 faq.admin.tokens 配置（{}）",
                        DB_RETRY_BACKOFF_MILLIS / 1000,
                        ex.getMessage());
            }
            dbUnavailableUntil = System.currentTimeMillis() + DB_RETRY_BACKOFF_MILLIS;
            byHash = null;
            loadedAt = Instant.now();
            return null;
        }
    }

    /** 令牌摘要（小写十六进制）。表里只存这个，明文永不落库。 */
    public static String sha256(String raw) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] bytes = digest.digest(raw.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(bytes.length * 2);
            for (byte b : bytes) {
                hex.append(Character.forDigit((b >> 4) & 0xF, 16));
                hex.append(Character.forDigit(b & 0xF, 16));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("JVM 不支持 SHA-256", ex);
        }
    }
}
