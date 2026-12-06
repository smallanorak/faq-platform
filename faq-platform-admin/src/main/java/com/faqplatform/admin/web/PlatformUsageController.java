package com.faqplatform.admin.web;

import com.faqplatform.core.exception.BizException;
import com.faqplatform.core.exception.ErrorCode;
import com.faqplatform.core.web.ApiResponse;
import com.faqplatform.statistic.PlatformUsageQuery;
import com.faqplatform.statistic.QaStatAggregator;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 平台端跨租户用量视图（{@code X-Platform-Token}）。
 *
 * <p>治理租户不只看「建了几个租户」，还要看「各自用了多少」：给谁扩容、谁的配额闲着、
 * 哪个租户命中率异常低需要补 FAQ，都依赖这一张表。租户侧接口只能看自己，所以必须由平台端提供。</p>
 */
@Tag(name = "平台-用量视图", description = "跨租户调用量、命中率、耗时与 FAQ 存量")
@SecurityRequirement(name = "platform-token")
@RestController
@RequestMapping("/api/v1/platform/usage")
public class PlatformUsageController {

    private final PlatformUsageQuery platformUsageQuery;
    private final QaStatAggregator qaStatAggregator;

    public PlatformUsageController(PlatformUsageQuery platformUsageQuery, QaStatAggregator qaStatAggregator) {
        this.platformUsageQuery = platformUsageQuery;
        this.qaStatAggregator = qaStatAggregator;
    }

    @Operation(summary = "跨租户用量", description = "days 为窗口天数（含今天，默认 7，越界值由服务端裁剪）；" + "未产生调用的租户也会返回，计数为 0")
    @GetMapping
    public ApiResponse<PlatformUsageQuery.Report> usage(@RequestParam(defaultValue = "7") int days) {
        return ApiResponse.ok(platformUsageQuery.report(days));
    }

    @Operation(
            summary = "重算历史日聚合",
            description = "按日期区间从 qa_call_log 明细重算 qa_stat_daily，用于补齐计费字段或修复历史数据；"
                    + "单次最多 366 天，区间含首尾")
    @PostMapping("/rebuild")
    public ApiResponse<RebuildResult> rebuild(
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        if (from == null || to == null || to.isBefore(from)) {
            throw new BizException(ErrorCode.PARAM_INVALID, "日期区间不合法");
        }
        long days = ChronoUnit.DAYS.between(from, to) + 1;
        if (days > 366) {
            throw new BizException(ErrorCode.PARAM_INVALID, "单次补算不能超过 366 天");
        }
        int rows = 0;
        for (LocalDate date = from; !date.isAfter(to); date = date.plusDays(1)) {
            rows += qaStatAggregator.aggregate(date);
        }
        return ApiResponse.ok(new RebuildResult(from, to, (int) days, rows));
    }

    /** 补算结果：区间、天数、写入的租户行数。 */
    public record RebuildResult(LocalDate from, LocalDate to, int days, int tenantRows) {}
}
