package com.faqplatform.account.web;

import com.faqplatform.core.web.ApiResponse;
import com.faqplatform.statistic.QaStatTrend;
import com.faqplatform.statistic.TenantUsageQuery;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.List;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 门户用量看板：今日实时 + 近 N 天趋势 + 未命中 Top。
 *
 * <p>全部按当前登录租户取数，不接受 tenantId 入参，避免越权拼参数。</p>
 */
@Tag(name = "门户-用量", description = "今日概览、趋势与未命中问题")
@RestController
@RequestMapping("/api/v1/console/usage")
@ConditionalOnProperty(prefix = "faq.console", name = "enabled", havingValue = "true", matchIfMissing = true)
public class ConsoleUsageController {

    private final TenantUsageQuery usageQuery;

    public ConsoleUsageController(TenantUsageQuery usageQuery) {
        this.usageQuery = usageQuery;
    }

    @Operation(summary = "用量概览", description = "今日明细 + 本月计费口径 + 命中率/平均耗时")
    @GetMapping("/overview")
    public ApiResponse<TenantUsageQuery.Overview> overview() {
        return ApiResponse.ok(usageQuery.overview(ConsolePrincipal.tenantId()));
    }

    @Operation(summary = "用量趋势", description = "按天返回调用量、命中与生成次数，缺数据的天补 0")
    @GetMapping("/trend")
    public ApiResponse<List<QaStatTrend.DailyPoint>> trend(@RequestParam(defaultValue = "30") int days) {
        return ApiResponse.ok(usageQuery.trend(ConsolePrincipal.tenantId(), Math.min(Math.max(days, 1), 90)));
    }

    @Operation(summary = "未命中问题 Top", description = "近 N 天兜底问题按出现次数倒序，用于补 FAQ")
    @GetMapping("/top-missed")
    public ApiResponse<List<TenantUsageQuery.MissedQuestion>> topMissed(
            @RequestParam(defaultValue = "30") int days, @RequestParam(defaultValue = "10") int limit) {
        return ApiResponse.ok(usageQuery.topMissed(ConsolePrincipal.tenantId(), days, limit));
    }
}
