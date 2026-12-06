package com.faqplatform.account.web;

import com.faqplatform.account.config.ConsoleProperties;
import com.faqplatform.core.context.TenantContext;
import com.faqplatform.core.context.TenantInfo;
import com.faqplatform.core.exception.BizException;
import com.faqplatform.core.exception.ErrorCode;
import com.faqplatform.core.web.ApiResponse;
import com.faqplatform.openapi.service.AppCredentialService;
import com.faqplatform.tenant.service.TenantAdminService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import java.time.Instant;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 门户开通引导：选接入模式、看引导进度。
 *
 * <p>只回当前会话所属租户的数据；做「完成引导」时必须确认本人是该租户的 OWNER，
 * 避免将来引入成员后普通成员替租户把向导标成完成。</p>
 */
@Tag(name = "门户-开通引导", description = "接入模式选择与 4 步引导进度")
@RestController
@RequestMapping("/api/v1/console/onboarding")
@ConditionalOnProperty(prefix = "faq.console", name = "enabled", havingValue = "true", matchIfMissing = true)
public class ConsoleOnboardingController {

    private final TenantAdminService tenantAdminService;
    private final AppCredentialService appCredentialService;
    private final ConsoleProperties properties;

    public ConsoleOnboardingController(
            TenantAdminService tenantAdminService,
            AppCredentialService appCredentialService,
            ConsoleProperties properties) {
        this.tenantAdminService = tenantAdminService;
        this.appCredentialService = appCredentialService;
        this.properties = properties;
    }

    @Operation(summary = "引导进度", description = "接入模式、套餐、试用到期与凭据数量，供门户渲染 4 步向导")
    @GetMapping
    public ApiResponse<OnboardingView> progress() {
        long tenantId = requireTenantId();
        TenantAdminService.SelfServiceTenant tenant = tenantAdminService
                .findSelfService(tenantId)
                .orElseThrow(() -> new BizException(ErrorCode.TENANT_MISSING));
        return ApiResponse.ok(new OnboardingView(
                tenant.mode(),
                tenant.planCode(),
                tenant.trialEndsAt(),
                tenant.onboarded(),
                appCredentialService.countForTenant(tenantId),
                properties.trialDays()));
    }

    @Operation(summary = "选择接入模式", description = "FAQ 只走召回与兜底；BOT 未命中走生成；BOTH 两套入口都开放")
    @PutMapping("/mode")
    public ApiResponse<Void> updateMode(@Valid @RequestBody ModeRequest request) {
        long tenantId = requireTenantId();
        tenantAdminService.updateMode(tenantId, request.mode());
        return ApiResponse.ok(null);
    }

    @Operation(summary = "标记引导完成", description = "仅租户 OWNER 可标记；只影响门户提示，不影响鉴权")
    @PutMapping("/complete")
    public ApiResponse<Void> complete(HttpServletRequest http) {
        long tenantId = requireTenantId();
        long userId = requireUserId(http);
        boolean owner = tenantAdminService
                .findByOwner(userId)
                .map(tenant -> Long.valueOf(tenantId).equals(tenant.id()))
                .orElse(false);
        if (!owner) {
            throw new BizException(ErrorCode.ACCESS_DENIED, "只有租户所有者可以完成开通引导");
        }
        tenantAdminService.markOnboarded(tenantId);
        return ApiResponse.ok(null);
    }

    private long requireTenantId() {
        TenantInfo info = TenantContext.get();
        if (info == null || info.tenantId() == null) {
            throw new BizException(ErrorCode.TENANT_MISSING);
        }
        return info.tenantId();
    }

    private long requireUserId(HttpServletRequest request) {
        Object value = request.getAttribute(ConsoleAuthFilter.USER_ID_ATTR);
        if (value instanceof Long userId) {
            return userId;
        }
        throw new BizException(ErrorCode.USR_LOGIN_REQUIRED);
    }

    /**
     * @param mode         当前接入模式
     * @param planCode     套餐编码
     * @param trialEndsAt  试用到期时间
     * @param onboarded    引导是否已完成
     * @param appCount     已申请凭据数量
     * @param trialDays    试用天数（来自配置，前端用于文案）
     */
    public record OnboardingView(
            String mode, String planCode, Instant trialEndsAt, boolean onboarded, int appCount, int trialDays) {}

    /**
     * @param mode FAQ / BOT / BOTH
     */
    public record ModeRequest(@NotBlank(message = "mode 不能为空") String mode) {}
}
