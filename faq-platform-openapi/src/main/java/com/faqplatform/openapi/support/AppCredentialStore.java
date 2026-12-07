package com.faqplatform.openapi.support;

import com.faqplatform.core.crypto.SecretCipher;
import com.faqplatform.core.net.IpPolicy;
import com.faqplatform.openapi.config.OpenApiProperties;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 应用凭据解析：表优先、配置文件兜底，带进程内 TTL 缓存。
 *
 * <p>优先级为什么是「表优先」：平台端的 {@code /api/v1/platform/app} 是运维主路径，
 * 建完/停用后必须立即（或一个 TTL 内）生效；配置文件里的凭据只服务本地开发与遗留部署。
 * 若反过来，运维在平台端停用一个应用，会被 yml 里的同一 appId 悄悄"复活"，这是最危险的失效模式。</p>
 *
 * <p>缓存语义：只缓存「命中」与「表内已停用」两种结果，表内查不到不缓存——
 * 新建应用要能立刻用，不能被一次 miss 挡住 60 秒。命中缓存的代价是停用/轮换最长延迟一个 TTL，
 * 与租户缓存（{@code faq.tenant.cache-ttl}）保持一致的心智模型。</p>
 */
public class AppCredentialStore implements AppCredentialResolver {

    private static final Logger log = LoggerFactory.getLogger(AppCredentialStore.class);

    private static final String SQL_FIND =
            "SELECT tenant_id, app_secret, app_secret_cipher, status, max_qps, expires_at, ip_policy_mode "
                    + "FROM tenant_app WHERE app_id = ? AND deleted = 0";

    private static final String SQL_RULES = "SELECT cidr, expires_at FROM tenant_app_ip_rule "
            + "WHERE tenant_id = ? AND app_id = ? AND enabled = 1 "
            + "AND (expires_at IS NULL OR expires_at > CURRENT_TIMESTAMP(3)) ORDER BY id";

    private final JdbcTemplate jdbc;

    private final OpenApiProperties properties;

    /** 主密钥未配置时为 null：此时只能使用配置文件里的凭据，表内密文一律按不可用处理。 */
    private final SecretCipher cipher;

    private final long cacheTtlMillis;

    private final Map<String, CacheEntry> cache = new ConcurrentHashMap<>();

    private final Map<String, ResolvedAppCredential> configCredentials;

    /** 明文密钥只告警一次，避免每次请求刷日志。 */
    private final Set<String> plaintextWarned = ConcurrentHashMap.newKeySet();

    public AppCredentialStore(
            JdbcTemplate jdbc, OpenApiProperties properties, SecretCipher cipher, long cacheTtlMillis) {
        this.jdbc = jdbc;
        this.properties = properties;
        this.cipher = cipher;
        this.cacheTtlMillis = Math.max(cacheTtlMillis, 0L);
        this.configCredentials = buildConfigCredentials(properties);
    }

    private static Map<String, ResolvedAppCredential> buildConfigCredentials(OpenApiProperties properties) {
        Map<String, ResolvedAppCredential> credentials = new HashMap<>();
        for (OpenApiProperties.AppCredential app : properties.apps()) {
            credentials.put(app.appId(), ResolvedAppCredential.fromConfig(app));
        }
        return Map.copyOf(credentials);
    }

    @Override
    public Optional<ResolvedAppCredential> resolve(String appId) {
        if (appId == null || appId.isBlank()) {
            return Optional.empty();
        }
        String key = appId.trim();
        long now = System.currentTimeMillis();
        CacheEntry cached = cache.get(key);
        if (cached != null && cached.expireAt() > now) {
            return cached.credential();
        }

        DbResult result = loadFromDb(key);
        switch (result.status()) {
            case OK -> {
                cache.put(
                        key,
                        new CacheEntry(
                                Optional.of(result.credential()),
                                cacheExpireAt(now, result.expiresAtMillis(), result.rulesExpireAtMillis())));
                return Optional.of(result.credential());
            }
            case DISABLED -> {
                // 表里明确停用：不回落配置，否则配置里的同名 appId 会把停用状态覆盖掉
                cache.put(key, new CacheEntry(Optional.empty(), cacheExpireAt(now, result.expiresAtMillis(), 0L)));
                return Optional.empty();
            }
            case MISS -> {
                cache.remove(key);
                return Optional.ofNullable(configCredentials.get(key));
            }
            default -> {
                return Optional.empty();
            }
        }
    }

    /** 失效单个应用缓存：平台端写入后立即调用，不依赖 TTL。 */
    public void invalidate(String appId) {
        if (appId != null) {
            cache.remove(appId.trim());
        }
    }

    /** 全量失效：密钥轮换或排障时使用。 */
    public void invalidateAll() {
        cache.clear();
    }

    private DbResult loadFromDb(String appId) {
        List<Map<String, Object>> rows;
        try {
            rows = jdbc.queryForList(SQL_FIND, appId);
        } catch (RuntimeException ex) {
            // 数据库不可用时不阻断鉴权：回落配置文件，保证本地开发与应急场景仍可调用
            log.warn("读取 tenant_app 失败，本次鉴权回退配置文件凭据：appId={}, cause={}", appId, ex.toString());
            return DbResult.miss();
        }
        if (rows.isEmpty()) {
            return DbResult.miss();
        }
        Map<String, Object> row = rows.get(0);
        String status = row.get("status") == null ? "" : row.get("status").toString();
        if (!"ENABLED".equalsIgnoreCase(status)) {
            return DbResult.disabled();
        }
        Object tenantIdValue = row.get("tenant_id");
        if (!(tenantIdValue instanceof Number tenantIdNumber)) {
            log.error("tenant_app.app_id={} 的 tenant_id 非法，该应用视为不可用", appId);
            return DbResult.disabled();
        }
        String secret = resolveSecret(appId, row);
        if (secret == null) {
            return DbResult.disabled();
        }
        long expiresAtMillis = expiresAtMillis(row.get("expires_at"));
        if (expiresAtMillis > 0 && expiresAtMillis <= System.currentTimeMillis()) {
            log.info("tenant_app.app_id={} 的凭据已过期，视为不可用", appId);
            return DbResult.disabled();
        }
        long tenantId = tenantIdNumber.longValue();
        String mode = row.get("ip_policy_mode") == null
                ? "OFF"
                : row.get("ip_policy_mode").toString();
        IpPolicy ipPolicy;
        long rulesExpireAtMillis = 0L;
        try {
            List<Map<String, Object>> ruleRows = jdbc.queryForList(SQL_RULES, tenantId, appId);
            List<String> cidrs = new ArrayList<>(ruleRows.size());
            for (Map<String, Object> rule : ruleRows) {
                Object cidr = rule.get("cidr");
                if (cidr == null) {
                    throw new IllegalArgumentException("tenant_app_ip_rule.cidr 为空");
                }
                cidrs.add(cidr.toString());
                long ruleExpiresAt = expiresAtMillis(rule.get("expires_at"));
                if (ruleExpiresAt > 0 && (rulesExpireAtMillis == 0 || ruleExpiresAt < rulesExpireAtMillis)) {
                    rulesExpireAtMillis = ruleExpiresAt;
                }
            }
            ipPolicy = IpPolicy.of(mode, cidrs);
        } catch (RuntimeException ex) {
            log.error("读取应用 IP 策略失败，按拒绝全部处理：appId={}, cause={}", appId, ex.toString());
            return DbResult.disabled();
        }
        return DbResult.ok(
                new ResolvedAppCredential(appId, secret, tenantId, toInt(row.get("max_qps")), ipPolicy),
                expiresAtMillis,
                rulesExpireAtMillis);
    }

    /**
     * 缓存到期时刻：受缓存 TTL、凭据过期时间、最早一条规则到期时间三者中最早的约束。
     * 否则规则已过期但缓存仍命中，会多放行一个完整 TTL。
     */
    private long cacheExpireAt(long now, long credentialExpiresAtMillis, long ruleExpiresAtMillis) {
        long expireAt = now + cacheTtlMillis;
        if (credentialExpiresAtMillis > 0) {
            expireAt = Math.min(expireAt, credentialExpiresAtMillis);
        }
        if (ruleExpiresAtMillis > 0) {
            expireAt = Math.min(expireAt, ruleExpiresAtMillis);
        }
        return expireAt;
    }

    /** MySQL 的 {@code DATETIME} 经 Connector/J 出来是 {@link java.time.LocalDateTime}，H2 才是 Timestamp。 */
    private static long expiresAtMillis(Object value) {
        if (value instanceof java.sql.Timestamp timestamp) {
            return timestamp.toInstant().toEpochMilli();
        }
        if (value instanceof java.time.LocalDateTime localDateTime) {
            return localDateTime
                    .atZone(java.time.ZoneId.systemDefault())
                    .toInstant()
                    .toEpochMilli();
        }
        if (value instanceof java.util.Date date) {
            return date.toInstant().toEpochMilli();
        }
        return 0L;
    }

    private static int toInt(Object value) {
        return value instanceof Number number ? number.intValue() : 0;
    }

    /**
     * 密文优先、明文兼容。
     * <p>明文分支仅用于早期版本写入、尚未加密的历史行。解不开或缺失时该应用不可用，
     * 不会按空密钥放行。</p>
     */
    private String resolveSecret(String appId, Map<String, Object> row) {
        Object cipherValue = row.get("app_secret_cipher");
        String storedCipher = cipherValue == null ? null : cipherValue.toString();
        if (SecretCipher.isCipher(storedCipher)) {
            if (cipher == null) {
                log.error("tenant_app.app_id={} 存的是密文，但未配置 FAQ_APP_SECRET_KEY，无法解密；" + "该应用在补齐主密钥前不可用", appId);
                return null;
            }
            try {
                return cipher.decrypt(storedCipher);
            } catch (IllegalArgumentException ex) {
                log.error("tenant_app.app_id={} 密钥解密失败（主密钥不匹配或密文被篡改），该应用视为不可用", appId);
                return null;
            }
        }
        Object plainValue = row.get("app_secret");
        String plain = plainValue == null ? null : plainValue.toString();
        if (plain == null || plain.isBlank()) {
            log.error("tenant_app.app_id={} 既没有密文也没有明文密钥，该应用不可用", appId);
            return null;
        }
        if (plaintextWarned.add(appId)) {
            log.warn("tenant_app.app_id={} 仍在使用明文密钥，请通过平台端 PUT /api/v1/platform/app/{} 轮换一次以转成密文", appId, appId);
        }
        return plain;
    }

    private enum Status {
        OK,
        DISABLED,
        MISS
    }

    /**
     * @param status             表内状态
     * @param credential         仅 {@link Status#OK} 时有值
     * @param expiresAtMillis    凭据过期时间戳（毫秒），0 表示永不过期
     * @param rulesExpireAtMillis 最早一条 IP 规则到期时间戳（毫秒），0 表示没有到期规则
     */
    private record DbResult(
            Status status, ResolvedAppCredential credential, long expiresAtMillis, long rulesExpireAtMillis) {

        static DbResult ok(ResolvedAppCredential credential, long expiresAtMillis, long rulesExpireAtMillis) {
            return new DbResult(Status.OK, credential, expiresAtMillis, rulesExpireAtMillis);
        }

        static DbResult disabled() {
            return new DbResult(Status.DISABLED, null, 0L, 0L);
        }

        static DbResult miss() {
            return new DbResult(Status.MISS, null, 0L, 0L);
        }
    }

    /**
     * @param credential 命中时为凭据，停用/不可用时为 empty
     * @param expireAt   过期时间戳（毫秒）
     */
    private record CacheEntry(Optional<ResolvedAppCredential> credential, long expireAt) {}
}
