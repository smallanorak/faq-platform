package com.faqplatform.account.web;

import com.faqplatform.billing.config.BillingProperties;
import com.faqplatform.billing.service.BillingNoticeService;
import com.faqplatform.billing.service.BillingService;
import com.faqplatform.billing.service.PaymentService;
import com.faqplatform.core.exception.BizException;
import com.faqplatform.core.exception.ErrorCode;
import com.faqplatform.core.web.ApiResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 门户计费中心：套餐、订阅、余额、账单、充值/续费与订单查询。
 *
 * <p>金额一律用「分」传输，前端负责展示成元；余额由支付回调入账，由订阅/账单支付与按量消费扣减，不提供手工改余额接口。</p>
 */
@Tag(name = "门户-计费", description = "套餐对比、订阅续费、余额充值、账单与订单")
@RestController
@RequestMapping("/api/v1/console/billing")
@ConditionalOnProperty(prefix = "faq.console", name = "enabled", havingValue = "true", matchIfMissing = true)
public class ConsoleBillingController {

    private final BillingService billingService;

    private final PaymentService paymentService;

    private final BillingNoticeService noticeService;

    private final BillingProperties properties;

    public ConsoleBillingController(
            BillingService billingService,
            PaymentService paymentService,
            BillingNoticeService noticeService,
            BillingProperties properties) {
        this.billingService = billingService;
        this.paymentService = paymentService;
        this.noticeService = noticeService;
        this.properties = properties;
    }

    @Operation(summary = "计费概览", description = "当前套餐、本周期用量、余额与可用支付通道")
    @GetMapping("/overview")
    public ApiResponse<OverviewView> overview() {
        long tenantId = ConsolePrincipal.tenantId();
        return ApiResponse.ok(new OverviewView(
                billingService.plans(),
                billingService.subscription(tenantId).orElse(null),
                billingService.cycleUsage(tenantId),
                billingService.balance(tenantId),
                paymentService.channels(),
                properties.mockEnabled(),
                properties.paymentEnv(),
                properties.manual()));
    }

    @Operation(summary = "计费通知", description = "到期、逾期、支付失败等站内提醒；默认按时间倒序")
    @GetMapping("/notices")
    public ApiResponse<List<BillingNoticeService.NoticeView>> notices(
            @RequestParam(defaultValue = "false") boolean unreadOnly, @RequestParam(defaultValue = "20") int limit) {
        return ApiResponse.ok(noticeService.list(ConsolePrincipal.tenantId(), unreadOnly, limit));
    }

    @Operation(summary = "标记通知已读")
    @PostMapping("/notices/{id}/read")
    public ApiResponse<Void> readNotice(@PathVariable long id) {
        noticeService.markRead(ConsolePrincipal.tenantId(), id);
        return ApiResponse.ok(null);
    }

    @Operation(summary = "套餐列表", description = "按 sortNo 升序，含单价、额度与是否支持自有模型")
    @GetMapping("/plans")
    public ApiResponse<List<BillingService.PlanView>> plans() {
        return ApiResponse.ok(billingService.plans());
    }

    @Operation(summary = "账单列表")
    @GetMapping("/bills")
    public ApiResponse<BillingService.Page<BillingService.BillView>> bills(
            @RequestParam(defaultValue = "1") int page, @RequestParam(defaultValue = "10") int size) {
        return ApiResponse.ok(billingService.bills(ConsolePrincipal.tenantId(), page, size));
    }

    @Operation(summary = "导出账单 CSV", description = "全量账单，UTF-8 BOM，可直接用 Excel 打开")
    @GetMapping(value = "/bills/export", produces = "text/csv;charset=UTF-8")
    public ResponseEntity<byte[]> exportBills() {
        StringBuilder csv = new StringBuilder("账期,计费方式,调用次数,token,金额(分),已付(分),状态,出账时间\n");
        for (BillingService.BillView row : billingService.allBills(ConsolePrincipal.tenantId())) {
            csv.append(csv(
                            row.period(),
                            row.billingMode(),
                            String.valueOf(row.calls()),
                            String.valueOf(row.tokens()),
                            String.valueOf(row.amountCent()),
                            String.valueOf(row.paidCent()),
                            row.status(),
                            row.issuedAt() == null ? "" : row.issuedAt().toString()))
                    .append('\n');
        }
        return csvResponse("bills.csv", csv.toString());
    }

    @Operation(summary = "导出余额流水 CSV", description = "全量流水，UTF-8 BOM，可直接用 Excel 打开")
    @GetMapping(value = "/ledger/export", produces = "text/csv;charset=UTF-8")
    public ResponseEntity<byte[]> exportLedger() {
        StringBuilder csv = new StringBuilder("时间,类型,金额(分),余额(分),关联类型,关联单号,备注\n");
        for (BillingService.LedgerView row : billingService.allLedger(ConsolePrincipal.tenantId())) {
            csv.append(csv(
                            row.createdAt() == null ? "" : row.createdAt().toString(),
                            row.type(),
                            String.valueOf(row.amountCent()),
                            String.valueOf(row.balanceAfterCent()),
                            row.refType(),
                            row.refId(),
                            row.remark()))
                    .append('\n');
        }
        return csvResponse("ledger.csv", csv.toString());
    }

    private static ResponseEntity<byte[]> csvResponse(String filename, String body) {
        byte[] bytes = ("\uFEFF" + body).getBytes(StandardCharsets.UTF_8);
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + filename + "\"")
                .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
                .body(bytes);
    }

    private static String csv(String... values) {
        StringBuilder line = new StringBuilder();
        for (int i = 0; i < values.length; i++) {
            if (i > 0) {
                line.append(',');
            }
            String value = values[i] == null ? "" : values[i];
            if (value.contains(",") || value.contains("\"") || value.contains("\n")) {
                line.append('"').append(value.replace("\"", "\"\"")).append('"');
            } else {
                line.append(value);
            }
        }
        return line.toString();
    }

    @Operation(summary = "账单明细")
    @GetMapping("/bills/{id}")
    public ApiResponse<List<BillingService.BillItemView>> billItems(@PathVariable long id) {
        return ApiResponse.ok(billingService.billItems(ConsolePrincipal.tenantId(), id));
    }

    @Operation(summary = "支付账单", description = "从余额扣款；余额不足时先扣现有余额，账单转为 PARTIAL，充值后可继续支付")
    @PostMapping("/bills/{id}/pay")
    public ApiResponse<BillingService.BillPaymentResult> payBill(@PathVariable long id) {
        return ApiResponse.ok(billingService.payBill(ConsolePrincipal.tenantId(), id));
    }

    @Operation(summary = "在线支付账单", description = "按账单剩余未付金额创建 BILL 订单；支付成功只消账，不增加余额")
    @PostMapping("/bills/{id}/checkout")
    public ApiResponse<PaymentService.OrderView> checkoutBill(
            @PathVariable long id, @Valid @RequestBody ChannelRequest request) {
        return ApiResponse.ok(paymentService.createBillPayment(ConsolePrincipal.tenantId(), id, request.channel()));
    }

    @Operation(summary = "开关自动续订", description = "开启后到期前按余额自动扣月费并延长订阅")
    @PutMapping("/subscription/auto-renew")
    public ApiResponse<Void> autoRenew(@Valid @RequestBody AutoRenewRequest request) {
        billingService.setAutoRenew(ConsolePrincipal.tenantId(), request.enabled());
        return ApiResponse.ok(null);
    }

    @Operation(summary = "到期取消/恢复订阅", description = "只标记到期不续订，当前周期继续可用；到期后由任务降档到 FREE")
    @PutMapping("/subscription/cancel")
    public ApiResponse<Void> cancelSubscription(@Valid @RequestBody CancelRequest request) {
        billingService.setCancelAtPeriodEnd(ConsolePrincipal.tenantId(), request.cancel());
        return ApiResponse.ok(null);
    }

    @Operation(summary = "余额流水")
    @GetMapping("/ledger")
    public ApiResponse<BillingService.Page<BillingService.LedgerView>> ledger(
            @RequestParam(defaultValue = "1") int page, @RequestParam(defaultValue = "20") int size) {
        return ApiResponse.ok(billingService.ledger(ConsolePrincipal.tenantId(), page, size));
    }

    @Operation(summary = "余额充值下单", description = "返回 payUrl；MANUAL 通道不返回链接，按 manual 指引转账后等运营核销")
    @PostMapping("/recharge")
    public ApiResponse<PaymentService.OrderView> recharge(@Valid @RequestBody RechargeRequest request) {
        return ApiResponse.ok(
                paymentService.createRecharge(ConsolePrincipal.tenantId(), request.amountCent(), request.channel()));
    }

    @Operation(summary = "订阅续费下单", description = "仅 TIME 套餐；支付成功后订阅立即生效并把租户套餐字段对齐")
    @PostMapping("/subscribe")
    public ApiResponse<PaymentService.OrderView> subscribe(@Valid @RequestBody SubscribeRequest request) {
        return ApiResponse.ok(paymentService.createSubscribe(
                ConsolePrincipal.tenantId(), request.planCode(), request.months(), request.channel()));
    }

    @Operation(summary = "订单详情", description = "支付页轮询用，只返回本租户订单")
    @GetMapping("/orders/{outTradeNo}")
    public ApiResponse<PaymentService.OrderView> order(@PathVariable String outTradeNo) {
        return ApiResponse.ok(paymentService
                .find(ConsolePrincipal.tenantId(), outTradeNo)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "订单不存在")));
    }

    @Operation(summary = "同步订单状态", description = "主动查单；已支付则立即入账，重复调用无副作用")
    @PostMapping("/orders/{outTradeNo}/sync")
    public ApiResponse<PaymentService.OrderView> sync(@PathVariable String outTradeNo) {
        return ApiResponse.ok(paymentService.sync(ConsolePrincipal.tenantId(), outTradeNo));
    }

    @Operation(summary = "沙箱模拟支付", description = "仅 MOCK 通道可用，等价于渠道回调；生产环境关闭沙箱通道后自动 404")
    @PostMapping("/orders/{outTradeNo}/mock-pay")
    public ApiResponse<PaymentService.OrderView> mockPay(@PathVariable String outTradeNo) {
        return ApiResponse.ok(paymentService.settleMockOrder(ConsolePrincipal.tenantId(), outTradeNo));
    }

    /**
     * @param amountCent 充值金额（分），100 ~ 100000000
     * @param channel    MANUAL/WECHAT/ALIPAY；开发环境可显式传 MOCK
     */
    public record RechargeRequest(
            @Min(value = 100, message = "充值金额至少 1 元") @Max(value = 100_000_000, message = "单笔充值不超过 100 万元")
                    long amountCent,
            @NotBlank(message = "支付通道不能为空") String channel) {}

    /**
     * @param months 购买月数，1 ~ 36
     */
    public record SubscribeRequest(
            @NotBlank(message = "planCode 不能为空") String planCode,
            @Min(value = 1, message = "至少购买 1 个月") @Max(value = 36, message = "单次最多购买 36 个月") int months,
            @NotBlank(message = "支付通道不能为空") String channel) {}

    /**
     * @param enabled true 开启自动续订，false 关闭
     */
    public record AutoRenewRequest(boolean enabled) {}

    public record CancelRequest(boolean cancel) {}

    /**
     * @param channel MANUAL/WECHAT/ALIPAY；开发环境可显式传 MOCK
     */
    public record ChannelRequest(@NotBlank(message = "支付通道不能为空") String channel) {}

    public record OverviewView(
            List<BillingService.PlanView> plans,
            BillingService.SubscriptionView subscription,
            BillingService.CycleUsage usage,
            long balanceCent,
            List<String> channels,
            boolean mockEnabled,
            String paymentEnv,
            BillingProperties.Manual manual) {}
}
