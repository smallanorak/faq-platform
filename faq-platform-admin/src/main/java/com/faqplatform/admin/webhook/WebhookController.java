package com.faqplatform.admin.webhook;

import com.faqplatform.core.context.TenantContext;
import com.faqplatform.core.context.TenantInfo;
import com.faqplatform.core.web.ApiResponse;
import com.faqplatform.core.web.PageResult;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.util.List;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 租户侧 WebHook 订阅接口。租户号一律取自令牌，不接受请求参数指定。
 */
@Tag(name = "租户-WebHook", description = "事件回调订阅与投递记录")
@SecurityRequirement(name = "admin-token")
@RestController
@RequestMapping("/api/v1/tenant/webhook")
@Validated
public class WebhookController {

    private final WebhookService webhookService;

    public WebhookController(WebhookService webhookService) {
        this.webhookService = webhookService;
    }

    @Operation(summary = "订阅列表（密钥只回掩码）")
    @GetMapping
    public ApiResponse<List<WebhookService.WebhookView>> list() {
        return ApiResponse.ok(webhookService.list(TenantContext.requireTenantId()));
    }

    @Operation(summary = "新建订阅")
    @PostMapping
    public ApiResponse<Long> create(@RequestBody WebhookRequest request) {
        return ApiResponse.ok(webhookService.create(
                TenantContext.requireTenantId(),
                request.url(),
                request.secret(),
                request.events(),
                request.enabled(),
                request.remark(),
                operator()));
    }

    @Operation(summary = "修改订阅（url/secret/events/enabled 均可只改其一）")
    @PutMapping("/{id}")
    public ApiResponse<Void> update(@PathVariable Long id, @RequestBody WebhookRequest request) {
        webhookService.update(
                TenantContext.requireTenantId(),
                id,
                request.url(),
                request.secret(),
                request.events(),
                request.enabled(),
                request.remark(),
                operator());
        return ApiResponse.ok(null);
    }

    @Operation(summary = "删除订阅（软删，投递记录保留）")
    @DeleteMapping("/{id}")
    public ApiResponse<Void> delete(@PathVariable Long id) {
        webhookService.delete(TenantContext.requireTenantId(), id, operator());
        return ApiResponse.ok(null);
    }

    @Operation(summary = "投递记录分页（status 可选 PENDING/SUCCESS/FAILED）")
    @GetMapping("/{id}/deliveries")
    public ApiResponse<PageResult<WebhookService.DeliveryView>> deliveries(
            @PathVariable Long id,
            @RequestParam(defaultValue = "1") @Min(1) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(200) int size,
            @RequestParam(required = false) String status) {
        return ApiResponse.ok(webhookService.deliveries(TenantContext.requireTenantId(), id, status, page, size));
    }

    @Operation(
            summary = "重投一条未成功的投递记录",
            description = "重置为 PENDING 并在下一轮扫描（≤15s）发出，记录 ID 与 X-FAQ-Delivery 不变；已 SUCCESS 的记录返回 409")
    @PostMapping("/{id}/deliveries/{deliveryId}/retry")
    public ApiResponse<WebhookService.DeliveryView> retry(@PathVariable Long id, @PathVariable Long deliveryId) {
        return ApiResponse.ok(webhookService.retry(TenantContext.requireTenantId(), id, deliveryId, operator()));
    }

    @Operation(summary = "立即发一条测试事件，返回对方响应码与耗时")
    @PostMapping("/{id}/test")
    public ApiResponse<WebhookService.TestResult> test(@PathVariable Long id) {
        return ApiResponse.ok(webhookService.test(TenantContext.requireTenantId(), id));
    }

    private String operator() {
        TenantInfo info = TenantContext.get();
        return info == null || info.appId() == null ? "admin" : info.appId();
    }
}
