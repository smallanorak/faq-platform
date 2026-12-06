package com.faqplatform.billing.web;

import com.faqplatform.billing.service.BillingMeterBackfillService;
import com.faqplatform.billing.service.BillingService;
import com.faqplatform.billing.service.PaymentReconcileService;
import com.faqplatform.billing.service.PaymentService;
import com.faqplatform.core.audit.AuditAction;
import com.faqplatform.core.context.TenantContext;
import com.faqplatform.core.event.FaqAuditEvent;
import com.faqplatform.core.exception.BizException;
import com.faqplatform.core.exception.ErrorCode;
import com.faqplatform.core.web.ApiResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.time.LocalDate;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 平台运营侧计费操作：线下转账核销与租户计费账户治理。
 *
 * <p>{@code PlatformAuthFilter} 已覆盖 {@code /api/v1/platform/*}，这里不再重复鉴权；
 * 操作人从过滤器写入的 appId 位取（平台令牌名）。</p>
 *
 * <p>授信与消费上限不能只躺在表里：运营需要按合同调整，也要能在欠费或风控时暂停生成。
 * 所有账户写操作都记 {@code PLATFORM_BILLING_UPDATE} 审计。</p>
 */
@Tag(name = "platform-计费治理", description = "平台端订单核销与计费账户治理")
@SecurityRequirement(name = "platform-token")
@RestController
@RequestMapping("/api/v1/platform/billing")
public class PlatformBillingController {

    private final PaymentService paymentService;
    private final BillingService billingService;
    private final BillingMeterBackfillService backfillService;
    private final PaymentReconcileService reconcileService;
    private final ApplicationEventPublisher eventPublisher;

    public PlatformBillingController(
            PaymentService paymentService,
            BillingService billingService,
            BillingMeterBackfillService backfillService,
            PaymentReconcileService reconcileService,
            ApplicationEventPublisher eventPublisher) {
        this.paymentService = paymentService;
        this.billingService = billingService;
        this.backfillService = backfillService;
        this.reconcileService = reconcileService;
        this.eventPublisher = eventPublisher;
    }

    @PostMapping("/orders/{outTradeNo}/confirm")
    @Operation(summary = "人工核销订单", description = "对 MANUAL 通道订单确认到账；重复核销返回 400，不会重复入账")
    public ApiResponse<PaymentService.OrderView> confirm(@PathVariable String outTradeNo) {
        return ApiResponse.ok(paymentService.confirmManual(outTradeNo, operator()));
    }

    @Operation(summary = "平台退款", description = "充值/账单订单原路退款；订阅退款走线下。渠道成功后回退本地账单或余额")
    @PostMapping("/orders/{outTradeNo}/refund")
    public ApiResponse<PaymentService.RefundView> refund(
            @PathVariable String outTradeNo, @RequestBody RefundRequest request) {
        PaymentService.RefundView view =
                paymentService.refundByPlatform(outTradeNo, request.amountCent(), request.reason(), operator());
        eventPublisher.publishEvent(new FaqAuditEvent(
                null,
                AuditAction.PLATFORM_BILLING_UPDATE.name(),
                "payment-refund:" + outTradeNo,
                "amountCent=" + request.amountCent() + ",refundNo=" + view.outRefundNo() + ",reason="
                        + request.reason(),
                operator()));
        return ApiResponse.ok(view);
    }

    @Operation(summary = "订单退款记录", description = "按平台订单号查看历次退款")
    @GetMapping("/orders/{outTradeNo}/refunds")
    public ApiResponse<java.util.List<PaymentService.RefundView>> refunds(@PathVariable String outTradeNo) {
        return ApiResponse.ok(paymentService.refundsByPlatform(outTradeNo));
    }

    @Operation(summary = "渠道对账", description = "按日期区间逐笔查渠道，差异写入 payment_reconcile_diff；不自动补账")
    @PostMapping("/reconcile/channel")
    public ApiResponse<PaymentReconcileService.ReconcileSummary> reconcileChannel(
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(defaultValue = "300") int limit) {
        return ApiResponse.ok(reconcileService.reconcile(from, to, limit));
    }

    @Operation(summary = "渠道对账差异", description = "默认返回 OPEN，可按 RESOLVED/IGNORED 过滤")
    @GetMapping("/reconcile/diffs")
    public ApiResponse<java.util.List<PaymentReconcileService.DiffView>> reconcileDiffs(
            @RequestParam(defaultValue = "OPEN") String status, @RequestParam(defaultValue = "100") int limit) {
        return ApiResponse.ok(reconcileService.diffs(status, limit));
    }

    @Operation(summary = "处理渠道对账差异", description = "仅标记 RESOLVED/IGNORED，不触发补账")
    @PostMapping("/reconcile/diffs/{id}/resolve")
    public ApiResponse<Void> resolveReconcileDiff(@PathVariable long id, @RequestBody ResolveDiffRequest request) {
        reconcileService.resolve(id, request.status(), operator(), request.note());
        return ApiResponse.ok(null);
    }

    @Operation(summary = "平台收入视图", description = "按入账时间统计充值/订阅收入，按开票时间统计账单应收实收；区间含首尾")
    @GetMapping("/revenue")
    public ApiResponse<PaymentService.RevenueSummary> revenue(
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        if (from.isAfter(to)) {
            throw new BizException(ErrorCode.PARAM_INVALID, "日期区间不合法");
        }
        if (from.plusDays(366).isBefore(to)) {
            throw new BizException(ErrorCode.PARAM_INVALID, "单次统计不能超过 366 天");
        }
        return ApiResponse.ok(paymentService.revenue(from, to));
    }

    @Operation(summary = "查看租户计费账户", description = "返回余额、授信、预留、实时未出账与可用额度，口径与额度闸门一致")
    @GetMapping("/tenants/{tenantId}/account")
    public ApiResponse<BillingService.AccountView> account(@PathVariable long tenantId) {
        return ApiResponse.ok(billingService.account(tenantId));
    }

    @Operation(summary = "调整租户计费账户", description = "只改授信、消费上限与状态；余额变动仍走充值/账单，不在这里改")
    @PutMapping("/tenants/{tenantId}/account")
    public ApiResponse<BillingService.AccountView> update(
            @PathVariable long tenantId, @RequestBody AccountUpdateRequest request) {
        billingService.updateAccount(tenantId, request.creditLimitCent(), request.spendCapCent(), request.status());
        eventPublisher.publishEvent(new FaqAuditEvent(
                tenantId,
                AuditAction.PLATFORM_BILLING_UPDATE.name(),
                "billing-account",
                "creditLimitCent=" + request.creditLimitCent() + ",spendCapCent=" + request.spendCapCent() + ",status="
                        + request.status(),
                operator()));
        return ApiResponse.ok(billingService.account(tenantId));
    }

    @Operation(summary = "回填计费计量", description = "按切换日回填旧统计/明细到 billing_meter_daily；dryRun=true 只返回汇总")
    @PostMapping("/meter/rebuild")
    public ApiResponse<BillingMeterBackfillService.BackfillSummary> rebuildMeter(
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(defaultValue = "false") boolean dryRun) {
        BillingMeterBackfillService.BackfillSummary summary = backfillService.rebuild(from, to, dryRun);
        if (!dryRun) {
            eventPublisher.publishEvent(new FaqAuditEvent(
                    null,
                    AuditAction.PLATFORM_BILLING_UPDATE.name(),
                    "billing-meter-backfill",
                    "from=" + from + ",to=" + to + ",tenantDays=" + summary.tenantDays() + ",calls="
                            + summary.calls() + ",promptTokens=" + summary.promptTokens() + ",completionTokens="
                            + summary.completionTokens(),
                    operator()));
        }
        return ApiResponse.ok(summary);
    }

    @Operation(summary = "检查计量覆盖", description = "对比切换日前 billing_meter_daily 与旧统计/明细，返回逐租户差异")
    @GetMapping("/meter/coverage")
    public ApiResponse<BillingMeterBackfillService.CoverageReport> meterCoverage(
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        return ApiResponse.ok(backfillService.coverage(from, to));
    }

    private String operator() {
        return TenantContext.get() == null || TenantContext.get().appId() == null
                ? "platform"
                : TenantContext.get().appId();
    }

    public record AccountUpdateRequest(long creditLimitCent, long spendCapCent, String status) {}

    public record RefundRequest(long amountCent, String reason) {}

    public record ResolveDiffRequest(String status, String note) {}
}
