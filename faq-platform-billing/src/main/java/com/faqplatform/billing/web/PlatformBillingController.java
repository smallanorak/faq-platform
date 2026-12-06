package com.faqplatform.billing.web;

import com.faqplatform.billing.service.PaymentService;
import com.faqplatform.core.web.ApiResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 平台运营侧计费操作：线下转账核销。
 *
 * <p>{@code PlatformAuthFilter} 已覆盖 {@code /api/v1/platform/*}，这里不再重复鉴权；
 * 操作人从过滤器写入的 appId 位取（平台令牌名）。</p>
 */
@RestController
@RequestMapping("/api/v1/platform/billing")
@Tag(name = "platform-计费治理", description = "平台端订单核销")
public class PlatformBillingController {

    private final PaymentService paymentService;

    public PlatformBillingController(PaymentService paymentService) {
        this.paymentService = paymentService;
    }

    @PostMapping("/orders/{outTradeNo}/confirm")
    @Operation(summary = "人工核销订单", description = "对 MANUAL 通道订单确认到账；重复核销返回 400，不会重复入账")
    public ApiResponse<PaymentService.OrderView> confirm(@PathVariable String outTradeNo) {
        String operator = com.faqplatform.core.context.TenantContext.get() == null
                ? "platform"
                : com.faqplatform.core.context.TenantContext.get().appId();
        return ApiResponse.ok(paymentService.confirmManual(outTradeNo, operator));
    }
}
