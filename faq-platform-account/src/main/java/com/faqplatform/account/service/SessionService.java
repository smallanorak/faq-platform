package com.faqplatform.account.service;

import com.faqplatform.account.config.ConsoleProperties;
import com.faqplatform.account.crypto.PhoneCodec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 登录会话：只存令牌摘要，滑动续期。
 *
 * <p>为什么用库会话而不是 JWT：注销、改密、踢下线要立即生效，JWT 得再维护一张黑名单，
 * 反而更重。门户请求量远低于开放接口，一次唯一索引查询可以接受。</p>
 */
public class SessionService {

    private static final String SQL_INSERT = "INSERT INTO user_session "
            + "(user_id, tenant_id, token_hash, ip, user_agent, expires_at, last_seen_at, revoked) "
            + "VALUES (?, ?, ?, ?, ?, ?, ?, 0)";

    // 演示标记不落会话表，读取时 JOIN 账号：运营取消演示身份后，已登录的会话立刻不再只读。
    private static final String SQL_FIND = "SELECT s.id, s.user_id, s.tenant_id, s.expires_at, s.last_seen_at, "
            + "s.token_hash, COALESCE(u.demo, 0) AS demo FROM user_session s "
            + "LEFT JOIN user_account u ON u.id = s.user_id "
            + "WHERE s.token_hash = ? AND s.revoked = 0 AND s.expires_at > ?";

    private final JdbcTemplate jdbcTemplate;
    private final ConsoleProperties properties;
    private final Clock clock;

    public SessionService(JdbcTemplate jdbcTemplate, ConsoleProperties properties) {
        this(jdbcTemplate, properties, Clock.systemUTC());
    }

    SessionService(JdbcTemplate jdbcTemplate, ConsoleProperties properties, Clock clock) {
        this.jdbcTemplate = jdbcTemplate;
        this.properties = properties;
        this.clock = clock;
    }

    /** 创建会话并返回明文令牌；明文只在此刻出现一次，库里只有摘要。 */
    public String create(long userId, long tenantId, String ip, String userAgent) {
        String token = PhoneCodec.randomToken();
        Instant now = clock.instant();
        jdbcTemplate.update(
                SQL_INSERT,
                userId,
                tenantId,
                sha256(token),
                truncate(ip, 64),
                truncate(userAgent, 255),
                Timestamp.from(now.plus(properties.sessionTtl())),
                Timestamp.from(now));
        return token;
    }

    public Optional<SessionRow> resolve(String token) {
        if (token == null || token.isBlank()) {
            return Optional.empty();
        }
        List<SessionRow> rows = jdbcTemplate.query(
                SQL_FIND,
                (rs, rowNum) -> new SessionRow(
                        rs.getLong("id"),
                        rs.getLong("user_id"),
                        rs.getLong("tenant_id"),
                        rs.getTimestamp("expires_at").toInstant(),
                        rs.getTimestamp("last_seen_at") == null
                                ? null
                                : rs.getTimestamp("last_seen_at").toInstant(),
                        rs.getString("token_hash"),
                        rs.getBoolean("demo")),
                sha256(token),
                Timestamp.from(clock.instant()));
        return rows.stream().findFirst();
    }

    /** 按续期间隔写库：每个请求都写 last_seen 会把会话表打成写热点。 */
    public void renewIfDue(SessionRow row) {
        Instant now = clock.instant();
        Instant lastSeen = row.lastSeenAt();
        if (lastSeen != null && Duration.between(lastSeen, now).compareTo(properties.sessionRenewEvery()) < 0) {
            return;
        }
        jdbcTemplate.update(
                "UPDATE user_session SET last_seen_at = ?, expires_at = ? WHERE id = ?",
                Timestamp.from(now),
                Timestamp.from(now.plus(properties.sessionTtl())),
                row.id());
    }

    public void revoke(String token) {
        if (token == null || token.isBlank()) {
            return;
        }
        jdbcTemplate.update("UPDATE user_session SET revoked = 1 WHERE token_hash = ?", sha256(token));
    }

    /** 改密 / 注销账号时踢掉全部端。 */
    public void revokeAll(long userId) {
        jdbcTemplate.update("UPDATE user_session SET revoked = 1 WHERE user_id = ? AND revoked = 0", userId);
    }

    private static String sha256(String token) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(token.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception ex) {
            throw new IllegalStateException("会话令牌摘要失败", ex);
        }
    }

    private static String truncate(String value, int max) {
        if (value == null) {
            return null;
        }
        return value.length() <= max ? value : value.substring(0, max);
    }

    /**
     * @param id         会话主键
     * @param userId     账号 ID
     * @param tenantId   登录时选定的主租户
     * @param expiresAt  过期时间
     * @param lastSeenAt 上次续期时间
     * @param tokenHash  令牌摘要
     * @param demo       是否演示账号，演示账号只读
     */
    public record SessionRow(
            long id,
            long userId,
            long tenantId,
            Instant expiresAt,
            Instant lastSeenAt,
            String tokenHash,
            boolean demo) {}
}
