package com.faqplatform.admin.web;

import com.faqplatform.core.context.TenantContext;
import com.faqplatform.core.spi.TokenQuotaGuard;
import com.faqplatform.core.web.ApiResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 租户侧生成用量视图：回答「今天用了多少 token、还剩多少」。
 *
 * <p>额度按 {@code tenant.daily_token_limit}（0 表示不限），当日已用按 {@code qa_call_log}
 * 的 prompt / completion 两列合计。未装配实现时 available=false，管理台只读提示。</p>
 */
@Tag(name = "租户-生成用量", description = "当日生成 token 用量与额度")
@SecurityRequirement(name = "admin-token")
@RestController
@RequestMapping("/api/v1/tenant/llm-usage")
public class TokenUsageController {

    private final ObjectProvider<TokenQuotaGuard> guardProvider;

    public TokenUsageController(ObjectProvider<TokenQuotaGuard> guardProvider) {
        this.guardProvider = guardProvider;
    }

    @Operation(summary = "查询当前租户当日生成 token 用量")
    @GetMapping
    public ApiResponse<Usage> get() {
        TokenQuotaGuard guard = guardProvider.getIfAvailable();
        if (guard == null) {
            return ApiResponse.ok(new Usage(false, 0, 0, -1, false));
        }
        TokenQuotaGuard.TokenQuota quota = guard.quotaOf(TenantContext.requireTenantId());
        if (quota == null) {
            return ApiResponse.ok(new Usage(true, 0, 0, -1, false));
        }
        return ApiResponse.ok(
                new Usage(true, quota.dailyLimit(), quota.usedToday(), quota.remaining(), quota.limited()));
    }

    /**
     * @param available 当前部署是否具备配额存储（Lite 形态为 false）
     * @param dailyLimit 每日 token 额度，0 表示不限
     * @param usedToday  当日已用 token
     * @param remaining  当日剩余额度，未设额度时为 -1
     * @param limited    是否设了额度（dailyLimit &gt; 0）
     */
    public record Usage(boolean available, long dailyLimit, long usedToday, long remaining, boolean limited) {}
}
