package com.faqplatform.tenant.web;

import com.faqplatform.core.web.ApiResponse;
import com.faqplatform.tenant.service.TenantAdminService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 平台端租户治理接口（{@code X-Platform-Token}）。
 * <p>与租户侧 {@code /api/v1/tenant/**} 完全隔离：平台令牌无租户绑定，租户令牌打不到这里。</p>
 */
@Tag(name = "平台-租户治理", description = "开通、改配额、启停、失效缓存")
@SecurityRequirement(name = "platform-token")
@RestController
@RequestMapping("/api/v1/platform/tenant")
public class PlatformTenantController {

    private final TenantAdminService tenantAdminService;

    public PlatformTenantController(TenantAdminService tenantAdminService) {
        this.tenantAdminService = tenantAdminService;
    }

    @Operation(
            summary = "租户列表",
            description = "source 可选：SELF 自助注册 / INVITE 邀请开通 / PLATFORM 平台开通 / DEMO 演示账套，不传表示全部")
    @GetMapping
    public ApiResponse<List<TenantAdminService.TenantRow>> list(
            @RequestParam(required = false) String source) {
        return ApiResponse.ok(tenantAdminService.list(source));
    }

    @Operation(summary = "开通租户（ID 由雪花生成）", description = "source 默认 PLATFORM；代客户邀请开通传 INVITE，DEMO 不接受接口创建")
    @PostMapping
    public ApiResponse<TenantAdminService.TenantRow> create(@Valid @RequestBody CreateRequest request) {
        return ApiResponse.ok(tenantAdminService.create(
                request.code(),
                request.name(),
                request.maxFaq(),
                request.maxQps(),
                request.dailyTokenLimit(),
                request.source()));
    }

    @Operation(summary = "调整配额并失效本地缓存")
    @PutMapping("/{id}/quota")
    public ApiResponse<TenantAdminService.TenantRow> updateQuota(
            @PathVariable Long id, @Valid @RequestBody QuotaRequest request) {
        return ApiResponse.ok(
                tenantAdminService.updateQuota(id, request.maxFaq(), request.maxQps(), request.dailyTokenLimit()));
    }

    @Operation(summary = "启停租户")
    @PutMapping("/{id}/status")
    public ApiResponse<TenantAdminService.TenantRow> updateStatus(
            @PathVariable Long id, @RequestParam boolean enabled) {
        return ApiResponse.ok(tenantAdminService.updateStatus(id, enabled));
    }

    @Operation(
            summary = "改租户来源",
            description = "把内部造数租户从 SELF 拨回 PLATFORM，或把代客建账标成 INVITE；不接受改成 DEMO")
    @PutMapping("/{id}/source")
    public ApiResponse<TenantAdminService.TenantRow> updateSource(
            @PathVariable Long id, @Valid @RequestBody SourceRequest request) {
        return ApiResponse.ok(tenantAdminService.updateSource(id, request.source()));
    }

    /** 手动失效本地租户缓存；多实例下其他实例仍需等 TTL 过期。 */
    @Operation(summary = "手动失效本地租户缓存")
    @PostMapping("/{id}/invalidate")
    public ApiResponse<Void> invalidate(@PathVariable Long id) {
        tenantAdminService.invalidate(id);
        return ApiResponse.ok(null);
    }

    /**
     * @param code           租户编码，全局唯一，创建后不可改
     * @param name           租户名称
     * @param maxFaq         FAQ 条数上限
     * @param maxQps         每秒请求上限
     * @param dailyTokenLimit 每日生成 token 额度，0 表示不限
     * @param source         租户来源，空默认 PLATFORM；可选 INVITE
     */
    public record CreateRequest(
            @NotBlank String code,
            @NotBlank String name,
            @Min(1) int maxFaq,
            @Min(1) int maxQps,
            @Min(0) long dailyTokenLimit,
            String source) {}

    /**
     * @param maxFaq         FAQ 条数上限
     * @param maxQps         每秒请求上限
     * @param dailyTokenLimit 每日生成 token 额度，0 表示不限
     */
    public record QuotaRequest(@Min(1) int maxFaq, @Min(1) int maxQps, @Min(0) long dailyTokenLimit) {}

    /**
     * @param source 目标来源：SELF / INVITE / PLATFORM（DEMO 由迁移写入，不接受接口修改）
     */
    public record SourceRequest(@NotBlank String source) {}
}
