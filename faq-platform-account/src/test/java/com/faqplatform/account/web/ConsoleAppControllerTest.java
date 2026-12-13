package com.faqplatform.account.web;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.faqplatform.core.context.TenantContext;
import com.faqplatform.core.context.TenantInfo;
import com.faqplatform.core.web.GlobalExceptionHandler;
import com.faqplatform.openapi.service.AppCredentialService;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.validation.beanvalidation.LocalValidatorFactoryBean;

/**
 * 门户凭据接口契约：租户只来自会话、上限生效、密钥只在申请/轮换响应出现。
 */
class ConsoleAppControllerTest {

    private final ObjectMapper json = new ObjectMapper();
    private final AppCredentialService service = mock(AppCredentialService.class);
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.standaloneSetup(new ConsoleAppController(service, 3))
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
    @DisplayName("列表按会话租户查询")
    void listUsesSessionTenant() throws Exception {
        when(service.listForTenant(11L)).thenReturn(List.of(view("faq_abc")));

        mockMvc.perform(get("/api/v1/console/apps"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].appId").value("faq_abc"))
                .andExpect(jsonPath("$.data[0].secretMasked").value("v1:cipher"));
    }

    @Test
    @DisplayName("达到上限拒绝申请")
    void createRejectsWhenLimitReached() throws Exception {
        when(service.countForTenant(11L)).thenReturn(3);

        mockMvc.perform(post("/api/v1/console/apps")
                        .requestAttr(ConsoleAuthFilter.USER_ID_ATTR, 5L)
                        .contentType("application/json")
                        .content("{\"name\":\"门户\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("PARAM400"));
    }

    @Test
    @DisplayName("申请：一次回密钥，operator 落到账号维度")
    void createReturnsSecretOnce() throws Exception {
        when(service.countForTenant(11L)).thenReturn(0);
        when(service.createForTenant(eq(11L), eq("门户"), isNull(), any(), eq("ENFORCE"), eq(5L), eq("user:5")))
                .thenReturn(new AppCredentialService.IssuedApp(view("faq_new"), "once-only-secret"));

        mockMvc.perform(post("/api/v1/console/apps")
                        .requestAttr(ConsoleAuthFilter.USER_ID_ATTR, 5L)
                        .contentType("application/json")
                        .content(
                                "{\"name\":\"门户\",\"ipPolicyMode\":\"ENFORCE\","
                                        + "\"ipRules\":[{\"cidr\":\"203.0.113.0/24\",\"remark\":\"办公出口\"}]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.secret").value("once-only-secret"))
                .andExpect(jsonPath("$.data.app.appId").value("faq_new"));
    }

    @Test
    @DisplayName("轮换与删除走同一租户")
    void rotateAndDelete() throws Exception {
        when(service.rotateForTenant(11L, "faq_abc", "user:5"))
                .thenReturn(new AppCredentialService.IssuedApp(view("faq_abc"), "rotated-secret"));

        mockMvc.perform(post("/api/v1/console/apps/faq_abc/rotate").requestAttr(ConsoleAuthFilter.USER_ID_ATTR, 5L))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.secret").value("rotated-secret"));

        mockMvc.perform(delete("/api/v1/console/apps/faq_abc").requestAttr(ConsoleAuthFilter.USER_ID_ATTR, 5L))
                .andExpect(status().isOk());
        verify(service).deleteForTenant(11L, "faq_abc", "user:5");
    }

    @Test
    @DisplayName("修改过期时间：ISO 时间被正确解析并透传")
    void updatePassesExpiry() throws Exception {
        when(service.updateForTenant(eq(11L), eq("faq_abc"), any(), eq("user:5")))
                .thenReturn(view("faq_abc"));

        mockMvc.perform(put("/api/v1/console/apps/faq_abc")
                        .requestAttr(ConsoleAuthFilter.USER_ID_ATTR, 5L)
                        .contentType("application/json")
                        .content(
                                json.writeValueAsString(Map.of("enabled", false, "expiresAt", "2027-01-01T00:00:00Z"))))
                .andExpect(status().isOk());

        ArgumentCaptor<AppCredentialService.SelfUpdateCommand> captor =
                ArgumentCaptor.forClass(AppCredentialService.SelfUpdateCommand.class);
        verify(service).updateForTenant(eq(11L), eq("faq_abc"), captor.capture(), eq("user:5"));
        org.assertj.core.api.Assertions.assertThat(captor.getValue().expiresAt())
                .isEqualTo(Instant.parse("2027-01-01T00:00:00Z"));
        org.assertj.core.api.Assertions.assertThat(captor.getValue().enabled()).isFalse();
    }

    @Test
    @DisplayName("读取 IP 策略按会话租户")
    void getIpPolicyUsesSessionTenant() throws Exception {
        when(service.getIpPolicy(11L, "faq_abc"))
                .thenReturn(new AppCredentialService.IpPolicyView("faq_abc", "OBSERVE", "DB", List.of()));

        mockMvc.perform(get("/api/v1/console/apps/faq_abc/ip-policy"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.mode").value("OBSERVE"));
    }

    @Test
    @DisplayName("保存 IP 策略：模式与 CIDR 规则透传，操作人取会话账号")
    void saveIpPolicyPassesCommand() throws Exception {
        when(service.updateIpPolicy(eq(11L), eq("faq_abc"), any(), eq(5L), eq("user:5")))
                .thenReturn(new AppCredentialService.IpPolicyView("faq_abc", "ENFORCE", "DB", List.of()));

        mockMvc.perform(put("/api/v1/console/apps/faq_abc/ip-policy")
                        .requestAttr(ConsoleAuthFilter.USER_ID_ATTR, 5L)
                        .contentType("application/json")
                        .content(json.writeValueAsString(Map.of(
                                "mode",
                                "ENFORCE",
                                "rules",
                                List.of(Map.of("cidr", "203.0.113.0/24", "remark", "办公出口"))))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.mode").value("ENFORCE"));

        ArgumentCaptor<AppCredentialService.IpPolicyCommand> captor =
                ArgumentCaptor.forClass(AppCredentialService.IpPolicyCommand.class);
        verify(service).updateIpPolicy(eq(11L), eq("faq_abc"), captor.capture(), eq(5L), eq("user:5"));
        org.assertj.core.api.Assertions.assertThat(captor.getValue().mode()).isEqualTo("ENFORCE");
        org.assertj.core.api.Assertions.assertThat(captor.getValue().rules())
                .extracting(AppCredentialService.IpRuleCommand::cidr)
                .containsExactly("203.0.113.0/24");
    }

    @Test
    @DisplayName("缺少会话账号属性时按未登录拒绝")
    void missingUserAttributeIsUnauthorized() throws Exception {
        mockMvc.perform(delete("/api/v1/console/apps/faq_abc"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("USR1007"));
    }

    private static AppCredentialService.ConsoleAppView view(String appId) {
        return new AppCredentialService.ConsoleAppView(
                appId, "门户", "ENABLED", "v1:cipher", "DB", 0, null, Instant.parse("2026-01-01T00:00:00Z"), null, null);
    }
}
