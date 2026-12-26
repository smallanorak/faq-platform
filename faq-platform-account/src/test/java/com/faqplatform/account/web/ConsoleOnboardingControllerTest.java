package com.faqplatform.account.web;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.faqplatform.account.config.ConsoleProperties;
import com.faqplatform.core.context.TenantContext;
import com.faqplatform.core.context.TenantInfo;
import com.faqplatform.core.exception.BizException;
import com.faqplatform.core.exception.ErrorCode;
import com.faqplatform.core.web.GlobalExceptionHandler;
import com.faqplatform.openapi.service.AppCredentialService;
import com.faqplatform.tenant.service.TenantAdminService;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.validation.beanvalidation.LocalValidatorFactoryBean;

/**
 * 开通引导契约：进度取会话租户，模式非法直接 400，完成标记只认 OWNER。
 */
class ConsoleOnboardingControllerTest {

    private static final ConsoleProperties PROPERTIES = new ConsoleProperties(
            true,
            "faq_console_session",
            "faq_console_csrf",
            Duration.ofDays(7),
            Duration.ofMinutes(10),
            Duration.ofMinutes(5),
            Duration.ofSeconds(60),
            5,
            8,
            5,
            Duration.ofMinutes(15),
            "pepper",
            "",
            14,
            "TRIAL",
            "FREE",
            2,
            false,
            false);

    private final TenantAdminService tenantAdminService = mock(TenantAdminService.class);
    private final AppCredentialService appCredentialService = mock(AppCredentialService.class);
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.standaloneSetup(
                        new ConsoleOnboardingController(tenantAdminService, appCredentialService, PROPERTIES))
                .setControllerAdvice(new GlobalExceptionHandler())
                .setValidator(new LocalValidatorFactoryBean())
                .build();
        TenantContext.set(new TenantInfo(11L, null, "trace-1", "zh-CN"));
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
    }

    @Test
    @DisplayName("进度：模式、套餐、试用到期、凭据数一起返回")
    void progress() throws Exception {
        when(tenantAdminService.findSelfService(11L)).thenReturn(Optional.of(tenant("FAQ", false)));
        when(appCredentialService.countForTenant(11L)).thenReturn(1);

        mockMvc.perform(get("/api/v1/console/onboarding"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.mode").value("FAQ"))
                .andExpect(jsonPath("$.data.planCode").value("TRIAL"))
                .andExpect(jsonPath("$.data.appCount").value(1))
                .andExpect(jsonPath("$.data.trialDays").value(14));
    }

    @Test
    @DisplayName("模式：服务层校验拒绝时原样回 400")
    void invalidMode() throws Exception {
        org.mockito.Mockito.doThrow(new BizException(ErrorCode.PARAM_INVALID, "接入模式只能是 FAQ / BOT / BOTH"))
                .when(tenantAdminService)
                .updateMode(11L, "XYZ");

        mockMvc.perform(put("/api/v1/console/onboarding/mode")
                        .contentType("application/json")
                        .content("{\"mode\":\"XYZ\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("PARAM400"));
    }

    @Test
    @DisplayName("完成引导：OWNER 标记成功")
    void completeByOwner() throws Exception {
        when(tenantAdminService.findByOwner(5L)).thenReturn(Optional.of(tenant("BOTH", false)));

        mockMvc.perform(put("/api/v1/console/onboarding/complete").requestAttr(ConsoleAuthFilter.USER_ID_ATTR, 5L))
                .andExpect(status().isOk());
        verify(tenantAdminService).markOnboarded(11L);
    }

    @Test
    @DisplayName("完成引导：非 OWNER 403 且不落库")
    void completeRejectsNonOwner() throws Exception {
        when(tenantAdminService.findByOwner(6L)).thenReturn(Optional.empty());

        mockMvc.perform(put("/api/v1/console/onboarding/complete").requestAttr(ConsoleAuthFilter.USER_ID_ATTR, 6L))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ACCESS403"));
        verify(tenantAdminService, never()).markOnboarded(org.mockito.ArgumentMatchers.anyLong());
    }

    private static TenantAdminService.SelfServiceTenant tenant(String mode, boolean onboarded) {
        Instant trialEnd = Instant.parse("2026-12-20T00:00:00Z");
        return new TenantAdminService.SelfServiceTenant(
                11L, "t-11", "测试租户", mode, "TRIAL", "ENABLED", trialEnd, null, 100, 10, onboarded, "SELF");
    }
}
