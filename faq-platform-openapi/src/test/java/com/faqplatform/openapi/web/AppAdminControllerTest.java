package com.faqplatform.openapi.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.faqplatform.core.context.TenantContext;
import com.faqplatform.core.context.TenantInfo;
import com.faqplatform.openapi.service.AppCredentialService;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/**
 * 平台端凭据接口：缺省启用、operator 取平台令牌名、参数原样透传。
 */
class AppAdminControllerTest {

    private final AppCredentialService service = mock(AppCredentialService.class);

    private final AppAdminController controller = new AppAdminController(service);

    @AfterEach
    void clearContext() {
        TenantContext.clear();
    }

    @Test
    void createDefaultsToEnabledAndUsesTokenNameAsOperator() {
        TenantContext.set(new TenantInfo(null, "local-platform", "trace-1", "zh-CN"));
        when(service.create(any(), eq("local-platform"))).thenReturn(view());

        controller.create(
                new AppAdminController.CreateRequest("crm-portal", 1L, "CRM 门户", "crm-portal-secret-2026", null));

        ArgumentCaptor<AppCredentialService.CreateCommand> captor =
                ArgumentCaptor.forClass(AppCredentialService.CreateCommand.class);
        verify(service).create(captor.capture(), eq("local-platform"));
        assertTrue(captor.getValue().enabled(), "enabled 缺省必须是 true，避免签发完还要再点一次启用");
        assertEquals("crm-portal", captor.getValue().appId());
        assertEquals(1L, captor.getValue().tenantId());
    }

    @Test
    void createRespectsExplicitDisabled() {
        when(service.create(any(), any())).thenReturn(view());

        controller.create(
                new AppAdminController.CreateRequest("crm-portal", 1L, null, "crm-portal-secret-2026", false));

        ArgumentCaptor<AppCredentialService.CreateCommand> captor =
                ArgumentCaptor.forClass(AppCredentialService.CreateCommand.class);
        verify(service).create(captor.capture(), any());
        assertEquals(false, captor.getValue().enabled());
    }

    @Test
    void updatePassesNullFieldsAsNoChange() {
        when(service.update(eq("crm-portal"), any(), any())).thenReturn(view());

        controller.update("crm-portal", new AppAdminController.UpdateRequest(null, null, null, null));

        ArgumentCaptor<AppCredentialService.UpdateCommand> captor =
                ArgumentCaptor.forClass(AppCredentialService.UpdateCommand.class);
        verify(service).update(eq("crm-portal"), captor.capture(), any());
        assertEquals(null, captor.getValue().tenantId(), "null 表示不改，不能变成 0 或清空");
        assertEquals(null, captor.getValue().secret(), "没传密钥就不轮换");
    }

    @Test
    void listDelegates() {
        when(service.list()).thenReturn(List.of(view()));

        assertEquals(1, controller.list().data().size());
    }

    @Test
    void forceIpPolicyOffUsesPlatformOperator() {
        TenantContext.set(new TenantInfo(null, "ops-platform", "trace-3", "zh-CN"));
        when(service.forceIpPolicyOff(eq("crm-portal"), any())).thenReturn(view());

        controller.forceIpPolicyOff("crm-portal");

        verify(service).forceIpPolicyOff("crm-portal", "ops-platform");
    }

    @Test
    void deleteDelegatesWithOperator() {
        TenantContext.set(new TenantInfo(null, "ops-platform", "trace-2", "zh-CN"));

        controller.delete("crm-portal");

        verify(service).delete("crm-portal", "ops-platform");
    }

    @Test
    void saveIpPolicyResolvesOwnerTenantAndKeepsRules() {
        TenantContext.set(new TenantInfo(null, "ops-platform", "trace-4", "zh-CN"));
        when(service.tenantIdOf("crm-portal")).thenReturn(9L);
        when(service.updateIpPolicy(eq(9L), eq("crm-portal"), any(), any(), any()))
                .thenReturn(null);

        controller.updateIpPolicy(
                "crm-portal",
                new AppAdminController.IpPolicyRequest(
                        "ENFORCE",
                        List.of(new AppAdminController.IpRuleRequest("203.0.113.0/24", "办公出口", true, null))));

        ArgumentCaptor<AppCredentialService.IpPolicyCommand> captor =
                ArgumentCaptor.forClass(AppCredentialService.IpPolicyCommand.class);
        verify(service).updateIpPolicy(eq(9L), eq("crm-portal"), captor.capture(), any(), eq("ops-platform"));
        assertEquals("ENFORCE", captor.getValue().mode());
        assertEquals(1, captor.getValue().rules().size(), "规则要原样带到服务层，不能丢");
        assertEquals("203.0.113.0/24", captor.getValue().rules().get(0).cidr());
    }

    @Test
    void readIpPolicyUsesOwnerTenant() {
        when(service.tenantIdOf("crm-portal")).thenReturn(9L);
        when(service.getIpPolicy(9L, "crm-portal")).thenReturn(null);

        controller.getIpPolicy("crm-portal");

        verify(service).getIpPolicy(9L, "crm-portal");
    }

    private AppCredentialService.AppView view() {
        return new AppCredentialService.AppView("crm-portal", 1L, "CRM 门户", "ENABLED", "crm-****2026", "DB", null);
    }
}
