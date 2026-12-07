package com.faqplatform.openapi.support;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.faqplatform.core.crypto.SecretCipher;
import com.faqplatform.openapi.config.OpenApiProperties;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 凭据解析：表优先、配置兜底、停用不回退、缓存与失效。
 */
class AppCredentialStoreTest {

    private static final String KEY_HEX = "00112233445566778899aabbccddeeff00112233445566778899aabbccddeeff";

    private final SecretCipher cipher = SecretCipher.fromHex(KEY_HEX).orElseThrow();

    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);

    private final OpenApiProperties properties = new OpenApiProperties(
            List.of(new OpenApiProperties.AppCredential("config-app", "config-secret", 9L, 0, "OFF", List.of())),
            300,
            Duration.ofMinutes(5),
            20,
            "memory",
            "X-App-Id",
            "X-Timestamp",
            "X-Nonce",
            "X-Signature",
            List.of());

    @Test
    void databaseCredentialWins() {
        when(jdbc.queryForList(anyString(), eq("db-app")))
                .thenReturn(List.of(row(2L, null, cipher.encrypt("db-secret"), "ENABLED")));
        AppCredentialStore store = store(cipher);

        Optional<ResolvedAppCredential> found = store.resolve("db-app");

        assertTrue(found.isPresent());
        assertEquals(2L, found.get().tenantId());
        assertEquals("db-secret", found.get().appSecret(), "密文必须被解开后再参与验签");
    }

    @Test
    void disabledInDatabaseDoesNotFallBackToConfig() {
        Map<String, Object> disabled = row(1L, null, cipher.encrypt("config-secret"), "DISABLED");
        when(jdbc.queryForList(anyString(), eq("config-app"))).thenReturn(List.of(disabled));
        AppCredentialStore store = store(cipher);

        assertTrue(store.resolve("config-app").isEmpty(), "表里明确停用后，不能被配置文件里的同名 appId 复活");
    }

    @Test
    void missingInDatabaseFallsBackToConfig() {
        when(jdbc.queryForList(anyString(), eq("config-app"))).thenReturn(List.of());
        AppCredentialStore store = store(cipher);

        Optional<ResolvedAppCredential> found = store.resolve("config-app");

        assertTrue(found.isPresent());
        assertEquals("config-secret", found.get().appSecret());
    }

    @Test
    void cipherRowWithoutMasterKeyIsUnavailable() {
        when(jdbc.queryForList(anyString(), eq("db-app")))
                .thenReturn(List.of(row(2L, null, cipher.encrypt("db-secret"), "ENABLED")));
        AppCredentialStore store = store(null);

        assertTrue(store.resolve("db-app").isEmpty(), "没有主密钥就不能假装能解密密文");
    }

    @Test
    void legacyPlaintextRowStillWorks() {
        when(jdbc.queryForList(anyString(), eq("legacy")))
                .thenReturn(List.of(row(3L, "legacy-secret", null, "ENABLED")));
        AppCredentialStore store = store(cipher);

        Optional<ResolvedAppCredential> found = store.resolve("legacy");

        assertTrue(found.isPresent());
        assertEquals("legacy-secret", found.get().appSecret(), "V7 之前的历史明文行要能继续用，轮换后再转密文");
    }

    @Test
    void hitIsCachedUntilInvalidated() {
        when(jdbc.queryForList(anyString(), eq("db-app")))
                .thenReturn(List.of(row(2L, null, cipher.encrypt("db-secret"), "ENABLED")));
        AppCredentialStore store = store(cipher);

        store.resolve("db-app");
        store.resolve("db-app");
        verify(jdbc, times(1)).queryForList(anyString(), eq("db-app"));

        store.invalidate("db-app");
        store.resolve("db-app");
        verify(jdbc, times(2)).queryForList(anyString(), eq("db-app"));
    }

    @Test
    void appLevelQpsIsLoaded() {
        Map<String, Object> row = row(2L, null, cipher.encrypt("db-secret"), "ENABLED");
        row.put("max_qps", 7);
        when(jdbc.queryForList(anyString(), eq("db-app"))).thenReturn(List.of(row));

        Optional<ResolvedAppCredential> found = store(cipher).resolve("db-app");

        assertTrue(found.isPresent());
        assertEquals(7, found.get().maxQps(), "应用级配额要能透传给限流过滤器");
    }

    @Test
    void ipPolicyAndRulesAreLoadedWithCredential() {
        Map<String, Object> row = row(2L, null, cipher.encrypt("db-secret"), "ENABLED");
        row.put("ip_policy_mode", "ENFORCE");
        when(jdbc.queryForList(anyString(), eq("db-app"))).thenReturn(List.of(row));
        Map<String, Object> rule = new HashMap<>();
        rule.put("cidr", "203.0.113.0/24");
        rule.put("expires_at", null);
        when(jdbc.queryForList(anyString(), eq(2L), eq("db-app"))).thenReturn(List.of(rule));

        ResolvedAppCredential found = store(cipher).resolve("db-app").orElseThrow();

        assertEquals(
                com.faqplatform.core.net.IpPolicy.Decision.ALLOW,
                found.ipPolicy().evaluate("203.0.113.9"));
        assertEquals(
                com.faqplatform.core.net.IpPolicy.Decision.DENY,
                found.ipPolicy().evaluate("198.51.100.8"));
    }

    @Test
    @DisplayName("规则到期后缓存随之失效，不额外放行一个 TTL")
    void ruleExpiryLimitsCacheLifetime() throws InterruptedException {
        Map<String, Object> row = row(2L, null, cipher.encrypt("db-secret"), "ENABLED");
        row.put("ip_policy_mode", "ENFORCE");
        when(jdbc.queryForList(anyString(), eq("db-app"))).thenReturn(List.of(row));
        Map<String, Object> rule = new HashMap<>();
        rule.put("cidr", "203.0.113.0/24");
        rule.put("expires_at", Timestamp.from(Instant.now().plusMillis(80)));
        when(jdbc.queryForList(anyString(), eq(2L), eq("db-app"))).thenReturn(List.of(rule), List.of());
        AppCredentialStore store = new AppCredentialStore(
                jdbc, properties, cipher, Duration.ofMinutes(1).toMillis());

        assertTrue(store.resolve("db-app").isPresent());
        Thread.sleep(150);

        assertTrue(store.resolve("db-app").isPresent(), "应用本身未停用");
        assertEquals(
                com.faqplatform.core.net.IpPolicy.Decision.DENY,
                store.resolve("db-app").orElseThrow().ipPolicy().evaluate("203.0.113.9"),
                "规则过期后必须重新加载并拒绝");
        verify(jdbc, times(2)).queryForList(anyString(), eq("db-app"));
    }

    @Test
    void expiredCredentialIsUnavailable() {
        Map<String, Object> row = row(2L, null, cipher.encrypt("db-secret"), "ENABLED");
        row.put("expires_at", Timestamp.from(Instant.now().minusSeconds(60)));
        when(jdbc.queryForList(anyString(), eq("db-app"))).thenReturn(List.of(row));

        assertTrue(store(cipher).resolve("db-app").isEmpty(), "过期凭据必须按不可用处理，且不能回落配置");
    }

    @Test
    void futureExpiryKeepsCredentialUsable() {
        Map<String, Object> row = row(2L, null, cipher.encrypt("db-secret"), "ENABLED");
        row.put("expires_at", Timestamp.from(Instant.now().plusSeconds(3600)));
        when(jdbc.queryForList(anyString(), eq("db-app"))).thenReturn(List.of(row));

        assertTrue(store(cipher).resolve("db-app").isPresent());
    }

    @Test
    void expiredCredentialAsLocalDateTimeIsUnavailable() {
        // MySQL Connector/J 对 DATETIME 返回 LocalDateTime，不是 Timestamp
        Map<String, Object> row = row(2L, null, cipher.encrypt("db-secret"), "ENABLED");
        row.put("expires_at", LocalDateTime.now().minusMinutes(1));
        when(jdbc.queryForList(anyString(), eq("db-app"))).thenReturn(List.of(row));

        assertTrue(store(cipher).resolve("db-app").isEmpty(), "真实 MySQL 驱动返回 LocalDateTime 时也必须判定过期");
    }

    private AppCredentialStore store(SecretCipher cipherOrNull) {
        return new AppCredentialStore(
                jdbc, properties, cipherOrNull, Duration.ofMinutes(1).toMillis());
    }

    private Map<String, Object> row(Long tenantId, String plainSecret, String cipherText, String status) {
        Map<String, Object> row = new HashMap<>();
        row.put("tenant_id", tenantId);
        row.put("app_secret", plainSecret);
        row.put("app_secret_cipher", cipherText);
        row.put("status", status);
        return row;
    }
}
