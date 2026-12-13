package com.faqplatform.openapi.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.faqplatform.core.crypto.SecretCipher;
import com.faqplatform.core.event.FaqAuditEvent;
import com.faqplatform.core.exception.BizException;
import com.faqplatform.core.exception.ErrorCode;
import com.faqplatform.core.tenant.TenantGuard;
import com.faqplatform.openapi.config.OpenApiProperties;
import com.faqplatform.openapi.support.AppCredentialStore;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 平台端凭据治理：入库必须加密、校验必须前置、审计必须落地。
 */
class AppCredentialServiceTest {

    private static final String KEY_HEX = "00112233445566778899aabbccddeeff00112233445566778899aabbccddeeff";

    private final SecretCipher cipher = SecretCipher.fromHex(KEY_HEX).orElseThrow();

    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);

    private final AppCredentialStore store = mock(AppCredentialStore.class);

    private final TenantGuard tenantGuard = mock(TenantGuard.class);

    private final List<Object> events = new ArrayList<>();

    private final OpenApiProperties properties = new OpenApiProperties(
            List.of(new OpenApiProperties.AppCredential("config-app", "config-secret-value", 1L, 0, "OFF", List.of())),
            300,
            Duration.ofMinutes(5),
            20,
            "memory",
            "X-App-Id",
            "X-Timestamp",
            "X-Nonce",
            "X-Signature",
            List.of());

    private AppCredentialService service;

    @BeforeEach
    void setUp() {
        service = new AppCredentialService(jdbc, properties, cipher, tenantGuard, store, events::add);
        when(jdbc.queryForList(anyString())).thenReturn(List.of());
        when(jdbc.queryForList(anyString(), any(Object[].class))).thenReturn(List.of());
    }

    @Test
    void createEncryptsSecretBeforeWriting() {
        when(jdbc.queryForList(anyString())).thenReturn(List.of(viewRow("crm-portal")));

        service.create(
                new AppCredentialService.CreateCommand(
                        "crm-portal",
                        1L,
                        "CRM 门户",
                        "crm-portal-secret-2026",
                        true,
                        null,
                        null,
                        List.of(new AppCredentialService.IpRuleCommand("10.0.0.0/8", "办公出口", true, null))),
                "ops");

        // 创建会同时写 tenant_app 和初始白名单，按参数筛出写凭据的那次
        org.mockito.ArgumentCaptor<Object[]> argsCaptor = org.mockito.ArgumentCaptor.forClass(Object[].class);
        verify(jdbc, atLeastOnce()).update(anyString(), argsCaptor.capture());
        Object[] credentialInsert = argsCaptor.getAllValues().stream()
                .filter(args -> args.length == 7
                        && "crm-portal".equals(args[1])
                        && args[2] instanceof String stored
                        && stored.startsWith(SecretCipher.PREFIX))
                .findFirst()
                .orElseThrow(() -> new AssertionError("没有写入加密后的签名密钥"));
        assertEquals("crm-portal-secret-2026", cipher.decrypt((String) credentialInsert[2]), "密文必须能解回原文");
        assertEquals(1L, credentialInsert[0]);
        assertEquals("ENABLED", credentialInsert[4]);
        assertEquals(0, credentialInsert[5]);
        assertEquals(null, credentialInsert[6]);
        verify(store, atLeastOnce()).invalidate("crm-portal");
        FaqAuditEvent audit = events.stream()
                .map(FaqAuditEvent.class::cast)
                .filter(event -> "APP_IP_POLICY_UPDATE".equals(event.action()))
                .findFirst()
                .orElseThrow();
        assertEquals("APP_IP_POLICY_UPDATE", audit.action());
        assertTrue(audit.detail().contains("mode=ENFORCE"), "创建时的白名单也要记审计");
        FaqAuditEvent created = events.stream()
                .map(FaqAuditEvent.class::cast)
                .filter(event -> "APP_CREATE".equals(event.action()))
                .findFirst()
                .orElseThrow();
        assertEquals("app:crm-portal", created.target());
        assertEquals("ops", created.operator());
    }

    @Test
    void createStoresAppQpsAndExpiry() {
        when(jdbc.queryForList(anyString())).thenReturn(List.of(viewRow("crm-portal")));
        Instant expiresAt = Instant.parse("2027-01-01T00:00:00Z");

        service.create(
                new AppCredentialService.CreateCommand(
                        "crm-portal",
                        1L,
                        "CRM 门户",
                        "crm-portal-secret-2026",
                        true,
                        30,
                        expiresAt,
                        List.of(new AppCredentialService.IpRuleCommand("10.0.0.0/8", null, true, null))),
                "ops");

        verify(jdbc)
                .update(
                        anyString(),
                        eq(1L),
                        eq("crm-portal"),
                        any(),
                        any(),
                        eq("ENABLED"),
                        eq(30),
                        eq(Timestamp.from(expiresAt)));
    }

    @Test
    void createRejectsWhenNoIpRuleProvided() {
        BizException ex = assertThrows(
                BizException.class,
                () -> service.create(
                        new AppCredentialService.CreateCommand(
                                "no-ip-app", 1L, null, "secret-value-123456", true),
                        "ops"));

        assertEquals(ErrorCode.PARAM_INVALID, ex.errorCode());
        assertTrue(ex.getMessage().contains("IP 白名单"), "必须提示白名单必填");
        verify(jdbc, never()).update(anyString(), any(Object[].class));
    }

    @Test
    void createRejectsWhenOnlyDisabledIpRule() {
        BizException ex = assertThrows(
                BizException.class,
                () -> service.create(
                        new AppCredentialService.CreateCommand(
                                "disabled-ip-app",
                                1L,
                                null,
                                "secret-value-123456",
                                true,
                                null,
                                null,
                                List.of(new AppCredentialService.IpRuleCommand("10.0.0.0/8", null, false, null))),
                        "ops"));

        assertEquals(ErrorCode.PARAM_INVALID, ex.errorCode());
    }

    @Test
    void createRejectsAppIdOwnedByConfigFile() {
        BizException ex = assertThrows(
                BizException.class,
                () -> service.create(
                        new AppCredentialService.CreateCommand("config-app", 1L, null, "secret-value-123456", true),
                        "ops"));

        assertEquals(ErrorCode.PARAM_INVALID, ex.errorCode());
        assertTrue(ex.getMessage().contains("配置文件"), "必须提示该 appId 归配置文件管");
    }

    @Test
    void createRejectsDuplicateAppId() {
        when(jdbc.queryForList(anyString(), any(Object[].class))).thenReturn(List.of(Map.of("id", 1)));

        BizException ex = assertThrows(
                BizException.class,
                () -> service.create(
                        new AppCredentialService.CreateCommand("dup-app", 1L, null, "secret-value-123456", true),
                        "ops"));

        assertEquals(ErrorCode.PARAM_INVALID, ex.errorCode());
        assertTrue(ex.getMessage().contains("已存在"));
    }

    @Test
    void createRejectsShortSecret() {
        BizException ex = assertThrows(
                BizException.class,
                () -> service.create(
                        new AppCredentialService.CreateCommand("short-app", 1L, null, "123456", true), "ops"));

        assertEquals(ErrorCode.PARAM_INVALID, ex.errorCode());
        assertTrue(ex.getMessage().contains("长度"));
    }

    @Test
    void createRejectsInvalidAppIdFormat() {
        BizException ex = assertThrows(
                BizException.class,
                () -> service.create(
                        new AppCredentialService.CreateCommand("CRM Portal", 1L, null, "secret-value-123456", true),
                        "ops"));

        assertEquals(ErrorCode.PARAM_INVALID, ex.errorCode());
    }

    @Test
    void createRejectsWhenMasterKeyMissing() {
        AppCredentialService withoutKey =
                new AppCredentialService(jdbc, properties, null, tenantGuard, store, events::add);

        BizException ex = assertThrows(
                BizException.class,
                () -> withoutKey.create(
                        new AppCredentialService.CreateCommand("no-key-app", 1L, null, "secret-value-123456", true),
                        "ops"));

        assertEquals(ErrorCode.PARAM_INVALID, ex.errorCode());
        assertTrue(ex.getMessage().contains("FAQ_APP_SECRET_KEY"));
    }

    @Test
    void createRequiresActiveTenant() {
        when(tenantGuard.requireActive(2L)).thenThrow(new BizException(ErrorCode.TENANT_DISABLED));

        assertThrows(
                BizException.class,
                () -> service.create(
                        new AppCredentialService.CreateCommand(
                                "disabled-tenant-app", 2L, null, "secret-value-123456", true),
                        "ops"));
    }

    @Test
    void updateRotatesSecretAndAudits() {
        when(jdbc.queryForList(anyString(), any(Object[].class))).thenReturn(List.of(currentRow()));
        when(jdbc.queryForList(anyString())).thenReturn(List.of(viewRow("crm-portal")));

        service.update(
                "crm-portal", new AppCredentialService.UpdateCommand(null, null, null, "rotated-secret-2027"), "ops");

        verify(jdbc)
                .update(
                        anyString(),
                        org.mockito.ArgumentMatchers.argThat(
                                (String stored) -> cipher.decrypt(stored).equals("rotated-secret-2027")),
                        eq("crm-portal"));
        verify(store).invalidate("crm-portal");
        FaqAuditEvent audit = (FaqAuditEvent) events.get(0);
        assertEquals("APP_UPDATE", audit.action());
        assertTrue(audit.detail().contains("secret=rotated"));
    }

    @Test
    void updateWithoutSecretDoesNotTouchCipher() {
        when(jdbc.queryForList(anyString(), any(Object[].class))).thenReturn(List.of(currentRow()));
        when(jdbc.queryForList(anyString())).thenReturn(List.of(viewRow("crm-portal")));

        service.update("crm-portal", new AppCredentialService.UpdateCommand(null, "新名字", false, null), "ops");

        verify(jdbc, never()).update(anyString(), any(String.class), eq("crm-portal"));
        FaqAuditEvent audit = (FaqAuditEvent) events.get(0);
        assertTrue(audit.detail().contains("status=DISABLED"));
    }

    @Test
    void updateMissingAppIs404() {
        BizException ex = assertThrows(
                BizException.class,
                () -> service.update(
                        "ghost-app", new AppCredentialService.UpdateCommand(null, null, null, null), "ops"));

        assertEquals(ErrorCode.NOT_FOUND, ex.errorCode());
    }

    @Test
    void deleteMissingAppIs404() {
        BizException ex = assertThrows(BizException.class, () -> service.delete("ghost-app", "ops"));

        assertEquals(ErrorCode.NOT_FOUND, ex.errorCode());
    }

    @Test
    void listMasksSecretsAndMergesConfigApps() {
        Map<String, Object> dbRow = viewRow("crm-portal");
        when(jdbc.queryForList(anyString())).thenReturn(List.of(dbRow));

        List<AppCredentialService.AppView> views = service.list();

        assertEquals(2, views.size(), "数据库应用与配置应用都要出现");
        AppCredentialService.AppView db = views.stream()
                .filter(v -> v.appId().equals("crm-portal"))
                .findFirst()
                .orElseThrow();
        assertEquals("v1:cipher", db.secretMasked(), "密文行只暴露标记，不暴露内容");
        assertEquals("DB", db.source());
        AppCredentialService.AppView config = views.stream()
                .filter(v -> v.appId().equals("config-app"))
                .findFirst()
                .orElseThrow();
        assertEquals("CONFIG", config.source());
        assertTrue(config.secretMasked().contains("****"), "配置文件凭据同样要掩码");
        assertFalse(config.secretMasked().contains("config-secret-value"));
        verify(jdbc, atLeastOnce()).queryForList(anyString());
    }

    private Map<String, Object> currentRow() {
        Map<String, Object> row = new HashMap<>();
        row.put("tenant_id", 1L);
        row.put("name", "CRM 门户");
        row.put("status", "ENABLED");
        return row;
    }

    private Map<String, Object> viewRow(String appId) {
        Map<String, Object> row = new HashMap<>();
        row.put("app_id", appId);
        row.put("tenant_id", 1L);
        row.put("name", "CRM 门户");
        row.put("status", "ENABLED");
        row.put("app_secret", null);
        row.put("app_secret_cipher", cipher.encrypt("crm-portal-secret-2026"));
        row.put("secret_rotated_at", null);
        row.put("updated_at", null);
        return row;
    }
}
