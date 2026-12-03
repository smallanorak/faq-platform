package com.faqplatform.admin.web;

import com.faqplatform.core.context.TenantContext;
import com.faqplatform.core.exception.BizException;
import com.faqplatform.core.exception.ErrorCode;
import com.faqplatform.core.web.ApiResponse;
import com.faqplatform.core.web.Limits;
import com.faqplatform.statistic.QaStatAggregator;
import com.faqplatform.statistic.QaStatOverview;
import com.faqplatform.statistic.QaStatTrend;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;

/**
 * 租户问答概览：命中率、未命中问题、负反馈数；以及历史区间补算。
 */
@Tag(name = "租户-统计", description = "问答概览与历史聚合补算")
@SecurityRequirement(name = "admin-token")
@RestController
@RequestMapping("/api/v1/tenant/stat")
public class StatController {

    private final QaStatOverview statOverview;
    private final QaStatAggregator aggregator;
    private final QaStatTrend trendService;

    public StatController(QaStatOverview statOverview, QaStatAggregator aggregator, QaStatTrend trendService) {
        this.statOverview = statOverview;
        this.aggregator = aggregator;
        this.trendService = trendService;
    }

    /**
     * @param days 统计窗口天数，1-{@value Limits#MAX_WINDOW_DAYS}；越界返回 400，响应里的 days 即实际生效窗口
     */
    @Operation(summary = "问答概览（days 1-90，越界 400）")
    @GetMapping("/overview")
    public ApiResponse<QaStatOverview.Overview> overview(@RequestParam(defaultValue = "7") int days) {
        Limits.requireDays(days, Limits.MAX_WINDOW_DAYS, "days");
        return ApiResponse.ok(statOverview.overview(TenantContext.requireTenantId(), days));
    }

    /**
     * 补算历史聚合行。聚合任务停过、或历史数据晚到（补录、异步落库延迟）后，用它把区间补回来。
     * <p>只作用于令牌绑定的租户；串行执行，最多 {@value Limits#MAX_BACKFILL_DAYS} 天，重复调用幂等。</p>
     */
    @Operation(summary = "历史区间聚合补算（单次最多 31 天，幂等）")
    @PostMapping("/aggregate")
    public ApiResponse<AggregateResult> aggregate(
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        Long tenantId = TenantContext.requireTenantId();
        if (from.isAfter(to)) {
            throw new BizException(ErrorCode.PARAM_INVALID, "起始日期不能晚于结束日期");
        }
        long span = ChronoUnit.DAYS.between(from, to) + 1;
        if (span > Limits.MAX_BACKFILL_DAYS) {
            throw new BizException(ErrorCode.PARAM_INVALID, "单次最多补算 " + Limits.MAX_BACKFILL_DAYS + " 天");
        }
        LocalDate today = LocalDate.now();
        if (to.isAfter(today)) {
            throw new BizException(ErrorCode.PARAM_INVALID, "结束日期不能晚于今天");
        }

        int days = 0;
        int rows = 0;
        for (LocalDate date = from; !date.isAfter(to); date = date.plusDays(1)) {
            rows += aggregator.aggregate(tenantId, date);
            days++;
        }
        return ApiResponse.ok(new AggregateResult(from, to, days, rows));
    }

    @Operation(summary = "按日趋势（days 1-90）", description = "缺聚合的日期自动回退明细；今天永远走明细")
    @GetMapping("/trend")
    public ApiResponse<List<QaStatTrend.DailyPoint>> trend(@RequestParam(defaultValue = "30") int days) {
        Limits.requireDays(days, Limits.MAX_WINDOW_DAYS, "days");
        return ApiResponse.ok(trendService.trend(TenantContext.requireTenantId(), days));
    }

    @Operation(summary = "Top 榜（高频问题 / 高命中 FAQ）", description = "source 可选 FAQ/FALLBACK/GENERATED/REJECTED")
    @GetMapping("/top")
    public ApiResponse<QaStatTrend.TopReport> top(@RequestParam(defaultValue = "7") int days,
                                                  @RequestParam(defaultValue = "10") int limit,
                                                  @RequestParam(required = false) String source) {
        Limits.requireDays(days, Limits.MAX_WINDOW_DAYS, "days");
        return ApiResponse.ok(trendService.top(TenantContext.requireTenantId(), days, limit, source));
    }

    /**
     * @param from  起始日期（含）
     * @param to    结束日期（含）
     * @param days  实际处理的天数
     * @param rows  写入/更新的租户日统计行数（没有数据的日期不计）
     */
    public record AggregateResult(LocalDate from, LocalDate to, int days, int rows) {
    }
}
