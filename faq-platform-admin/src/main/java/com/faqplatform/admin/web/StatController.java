package com.faqplatform.admin.web;

import com.faqplatform.core.context.TenantContext;
import com.faqplatform.core.exception.BizException;
import com.faqplatform.core.exception.ErrorCode;
import com.faqplatform.core.web.ApiResponse;
import com.faqplatform.statistic.QaStatAggregator;
import com.faqplatform.statistic.QaStatOverview;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;

/**
 * 租户问答概览：命中率、未命中问题、负反馈数；以及历史区间补算。
 */
@RestController
@RequestMapping("/api/v1/tenant/stat")
public class StatController {

    /** 单次补算的最大天数：串行聚合，跨度太大既慢又容易撞上其他租户的任务。 */
    private static final int MAX_BACKFILL_DAYS = 31;

    private final QaStatOverview statOverview;
    private final QaStatAggregator aggregator;

    public StatController(QaStatOverview statOverview, QaStatAggregator aggregator) {
        this.statOverview = statOverview;
        this.aggregator = aggregator;
    }

    @GetMapping("/overview")
    public ApiResponse<QaStatOverview.Overview> overview(@RequestParam(defaultValue = "7") int days) {
        return ApiResponse.ok(statOverview.overview(TenantContext.requireTenantId(), days));
    }

    /**
     * 补算历史聚合行。聚合任务停过、或历史数据晚到（补录、异步落库延迟）后，用它把区间补回来。
     * <p>只作用于令牌绑定的租户；串行执行，最多 {@value #MAX_BACKFILL_DAYS} 天，重复调用幂等。</p>
     */
    @PostMapping("/aggregate")
    public ApiResponse<AggregateResult> aggregate(
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        Long tenantId = TenantContext.requireTenantId();
        if (from.isAfter(to)) {
            throw new BizException(ErrorCode.PARAM_INVALID, "起始日期不能晚于结束日期");
        }
        long span = ChronoUnit.DAYS.between(from, to) + 1;
        if (span > MAX_BACKFILL_DAYS) {
            throw new BizException(ErrorCode.PARAM_INVALID, "单次最多补算 " + MAX_BACKFILL_DAYS + " 天");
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

    /**
     * @param from  起始日期（含）
     * @param to    结束日期（含）
     * @param days  实际处理的天数
     * @param rows  写入/更新的租户日统计行数（没有数据的日期不计）
     */
    public record AggregateResult(LocalDate from, LocalDate to, int days, int rows) {
    }
}
