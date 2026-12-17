package com.faqplatform.account.web;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.faqplatform.billing.config.BillingProperties;
import com.faqplatform.billing.service.BillingNoticeService;
import com.faqplatform.billing.service.BillingService;
import com.faqplatform.billing.service.PaymentService;
import com.faqplatform.core.context.TenantContext;
import com.faqplatform.core.context.TenantInfo;
import com.faqplatform.core.exception.BizException;
import com.faqplatform.core.exception.ErrorCode;
import com.faqplatform.core.web.GlobalExceptionHandler;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.validation.beanvalidation.LocalValidatorFactoryBean;

/**
 * 计费门户契约：租户来自会话、金额用分、沙箱支付受开关约束。
 */
class ConsoleBillingControllerTest {

    private final BillingService billing = mock(BillingService.class);

    private final PaymentService payment = mock(PaymentService.class);

    private final BillingNoticeService notices = mock(BillingNoticeService.class);

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        BillingProperties properties = new BillingProperties(
                true,
                Duration.ofHours(2),
                "",
                true,
                "SANDBOX",
                new BillingProperties.Manual("示例银行", "示例公司", "123", "附言"));
        mockMvc = MockMvcBuilders.standaloneSetup(new ConsoleBillingController(billing, payment, notices, properties))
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
    @DisplayName("概览：套餐、余额与通道一次返回，租户取自会话")
    void overviewReturnsPlansAndBalance() throws Exception {
        when(billing.plans()).thenReturn(List.of(plan()));
        when(billing.balance(11L)).thenReturn(5000L);
        when(payment.channels()).thenReturn(List.of("MANUAL", "MOCK"));

        mockMvc.perform(get("/api/v1/console/billing/overview"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.balanceCent").value(5000))
                .andExpect(jsonPath("$.data.plans[0].code").value("BASIC"))
                .andExpect(jsonPath("$.data.channels[1]").value("MOCK"));
    }

    @Test
    @DisplayName("充值：必须显式传支付通道，不再默认沙箱")
    void rechargeRequiresExplicitChannel() throws Exception {
        mockMvc.perform(post("/api/v1/console/billing/recharge")
                        .contentType("application/json")
                        .content("{\"amountCent\":10000}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("充值：显式传 MOCK 时金额单位是分")
    void rechargeWithExplicitMock() throws Exception {
        when(payment.createRecharge(11L, 10000L, "MOCK")).thenReturn(order("P1", "PENDING"));

        mockMvc.perform(post("/api/v1/console/billing/recharge")
                        .contentType("application/json")
                        .content("{\"amountCent\":10000,\"channel\":\"MOCK\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.outTradeNo").value("P1"));
    }

    @Test
    @DisplayName("充值：0 元被参数校验拦下")
    void rechargeRejectsZero() throws Exception {
        mockMvc.perform(post("/api/v1/console/billing/recharge")
                        .contentType("application/json")
                        .content("{\"amountCent\":0}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("订单：跨租户查不到返回 404")
    void orderOfOtherTenantIsNotFound() throws Exception {
        when(payment.find(11L, "PX")).thenReturn(Optional.empty());

        mockMvc.perform(get("/api/v1/console/billing/orders/PX")).andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("沙箱支付：只允许 MOCK 订单")
    void mockPayRejectsNonMockOrder() throws Exception {
        when(payment.settleMockOrder(11L, "P1")).thenThrow(new BizException(ErrorCode.PARAM_INVALID, "该订单不是沙箱通道"));

        mockMvc.perform(post("/api/v1/console/billing/orders/P1/mock-pay")).andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("同步订单：透传当前租户与订单号")
    void syncUsesSessionTenant() throws Exception {
        when(payment.sync(11L, "P1")).thenReturn(order("P1", "PAID"));

        mockMvc.perform(post("/api/v1/console/billing/orders/P1/sync"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("PAID"));
    }

    @Test
    @DisplayName("账单在线支付：透传租户、账单与显式通道")
    void billCheckoutUsesSessionTenant() throws Exception {
        when(payment.createBillPayment(11L, 7L, "MOCK")).thenReturn(order("P1", "PENDING"));

        mockMvc.perform(post("/api/v1/console/billing/bills/7/checkout")
                        .contentType("application/json")
                        .content("{\"channel\":\"MOCK\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.outTradeNo").value("P1"));
    }

    @Test
    @DisplayName("导出流水：备注里的公式被前缀打断，Excel 不会执行")
    void ledgerExportGuardsFormulaInjection() throws Exception {
        when(billing.allLedger(11L))
                .thenReturn(List.of(new BillingService.LedgerView(
                        1L,
                        "RECHARGE",
                        10000,
                        10000,
                        "ORDER",
                        "P1",
                        "=HYPERLINK(\"http://evil\",\"点我\")",
                        Instant.parse("2026-12-13T08:00:00Z"))));

        mockMvc.perform(get("/api/v1/console/billing/ledger/export"))
                .andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.content()
                        .string(org.hamcrest.Matchers.containsString("'=HYPERLINK")));
    }

    private static BillingService.PlanView plan() {
        return new BillingService.PlanView(
                "BASIC", "基础版", "TIME", 9900, "MONTH", 20000, 2000000, 150, 400, 30, 5000, true, 0, true, 200);
    }

    private static PaymentService.OrderView order(String no, String status) {
        return new PaymentService.OrderView(
                no,
                "RECHARGE",
                null,
                1,
                "MANUAL",
                10000,
                status,
                null,
                Instant.now().plusSeconds(3600),
                null,
                0L,
                null,
                "账户充值",
                null);
    }
}
