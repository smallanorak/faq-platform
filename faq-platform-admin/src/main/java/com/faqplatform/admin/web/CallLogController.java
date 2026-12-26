package com.faqplatform.admin.web;

import com.faqplatform.core.context.TenantContext;
import com.faqplatform.core.exception.BizException;
import com.faqplatform.core.exception.ErrorCode;
import com.faqplatform.core.web.ApiResponse;
import com.faqplatform.core.web.PageResult;
import com.faqplatform.statistic.CallLogQuery;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.time.LocalDate;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 租户侧问答调用明细：列表检索 + 按 traceId 反查。
 *
 * <p>用户的反馈只能是「那条答错了」，能给出的唯一句柄就是 traceId；
 * 但排障时更常见的是「昨天哪些问题没命中」，只有反查就没法按时间翻。
 * 所以这里同时提供分页列表（时间区间 + 来源过滤）与单条反查。</p>
 *
 * <p>租户隔离：两条路径都强制带令牌绑定的 tenantId，别的租户的数据一律看不到。</p>
 */
@Tag(name = "租户-排障", description = "问答调用明细检索与按 traceId 反查")
@SecurityRequirement(name = "admin-token")
@RestController
@RequestMapping("/api/v1/tenant/call-log")
public class CallLogController {

    private final CallLogQuery callLogQuery;

    public CallLogController(CallLogQuery callLogQuery) {
        this.callLogQuery = callLogQuery;
    }

    @Operation(
            summary = "分页检索调用明细",
            description = "按落库时间倒序；from/to 为自然日，to 含当天；source 取值 FAQ / GENERATED / FALLBACK / REJECTED")
    @GetMapping
    public ApiResponse<PageResult<CallLogQuery.CallLogDetail>> page(
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size,
            @RequestParam(required = false) String source,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        return ApiResponse.ok(callLogQuery.page(TenantContext.requireTenantId(), source, from, to, page, size));
    }

    @Operation(summary = "按 traceId 查询调用明细", description = "返回当时的提问原文、来源、最高分、命中 FAQ、耗时与反馈结论；" + "不是本租户的记录返回 404")
    @GetMapping("/{traceId}")
    public ApiResponse<CallLogQuery.CallLogDetail> byTraceId(@PathVariable String traceId) {
        if (traceId == null || traceId.isBlank() || traceId.length() > 64) {
            throw new BizException(ErrorCode.PARAM_INVALID, "traceId 长度必须在 1–64 之间");
        }
        return ApiResponse.ok(callLogQuery
                .findByTraceId(TenantContext.requireTenantId(), traceId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "本租户下没有这个 traceId")));
    }
}
