package com.faqplatform.account.web;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.faqplatform.core.context.TenantContext;
import com.faqplatform.core.context.TenantInfo;
import com.faqplatform.core.web.GlobalExceptionHandler;
import com.faqplatform.tenant.service.TenantModelConfigService;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.validation.beanvalidation.LocalValidatorFactoryBean;

/**
 * 模型设置契约：租户来自会话、Key 只回掩码、探测走独立接口。
 */
class ConsoleModelControllerTest {

    private final TenantModelConfigService service = mock(TenantModelConfigService.class);
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.standaloneSetup(new ConsoleModelController(service))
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
    @DisplayName("查询：没有自有配置时返回 PLATFORM")
    void currentReturnsPlatformByDefault() throws Exception {
        when(service.current(11L)).thenReturn(TenantModelConfigService.ModelView.platform());

        mockMvc.perform(get("/api/v1/console/model"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.source").value("PLATFORM"));
    }

    @Test
    @DisplayName("保存：租户与操作人来自会话，Key 透传后只回掩码")
    void savePassesSessionTenant() throws Exception {
        when(service.save(eq(11L), any(), eq(5L)))
                .thenReturn(new TenantModelConfigService.ModelView(
                        1L,
                        "CUSTOM",
                        "OPENAI_COMPAT",
                        "https://api.deepseek.com/v1",
                        "deepseek-chat",
                        "sk-****",
                        true,
                        Instant.parse("2026-12-06T00:00:00Z"),
                        true,
                        "连接正常",
                        true,
                        true,
                        "CUSTOM",
                        false));

        mockMvc.perform(put("/api/v1/console/model")
                        .requestAttr(ConsoleAuthFilter.USER_ID_ATTR, 5L)
                        .contentType("application/json")
                        .content("{\"source\":\"CUSTOM\",\"baseUrl\":\"https://api.deepseek.com/v1\","
                                + "\"model\":\"deepseek-chat\",\"apiKey\":\"sk-secret-123456\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.keyMasked").value("sk-****"))
                .andExpect(jsonPath("$.data.model").value("deepseek-chat"));

        ArgumentCaptor<TenantModelConfigService.SaveCommand> captor =
                ArgumentCaptor.forClass(TenantModelConfigService.SaveCommand.class);
        verify(service).save(eq(11L), captor.capture(), eq(5L));
        org.assertj.core.api.Assertions.assertThat(captor.getValue().apiKey()).isEqualTo("sk-secret-123456");
    }

    @Test
    @DisplayName("探测：失败也返回 200，由结果体说明")
    void probeReportsFailureInBody() throws Exception {
        when(service.probe(eq(11L), any()))
                .thenReturn(new TenantModelConfigService.ProbeResult(false, 12, "连接失败：ConnectException"));

        mockMvc.perform(post("/api/v1/console/model/test")
                        .contentType("application/json")
                        .content("{\"source\":\"CUSTOM\",\"baseUrl\":\"http://127.0.0.1:1/v1\","
                                + "\"model\":\"m\",\"apiKey\":\"sk-1\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.ok").value(false));
    }

    @Test
    @DisplayName("测试记录：按会话租户返回平台与自有模型最近探测")
    void probesReturnRecentRecords() throws Exception {
        when(service.recentProbes(11L, 10))
                .thenReturn(List.of(new TenantModelConfigService.ProbeLogView(
                        1L,
                        "PLATFORM",
                        "https://api.openai.com/v1",
                        "gpt-4o-mini",
                        false,
                        "NOT_CONFIGURED",
                        0,
                        "缺 API Key",
                        Instant.parse("2026-12-08T04:00:00Z"))));

        mockMvc.perform(get("/api/v1/console/model/probes").param("limit", "10"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].source").value("PLATFORM"))
                .andExpect(jsonPath("$.data[0].status").value("NOT_CONFIGURED"))
                .andExpect(jsonPath("$.data[0].message").value("缺 API Key"));
    }
}
