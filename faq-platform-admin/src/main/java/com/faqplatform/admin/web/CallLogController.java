package com.faqplatform.admin.web;

import com.faqplatform.core.context.TenantContext;
import com.faqplatform.core.exception.BizException;
import com.faqplatform.core.exception.ErrorCode;
import com.faqplatform.core.web.ApiResponse;
import com.faqplatform.statistic.CallLogQuery;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 租户侧按 traceId 反查问答明细。
 *
 * <p>用户的反馈只能是「那条答错了」，能给出的唯一句柄就是 traceId。之前这个 ID 只出现在响应体里，
 * 服务端没有任何入口能把它换回一条记录，排障只能连库。这里补上这一段。</p>
 *
 * <p>租户隔离：查询强制带令牌绑定的 tenantId，别的租户的 traceId 一律 404。</p>
 */
@Tag(name = "租户-排障", description = "按 traceId 反查一条问答调用明细")
@SecurityRequirement(name = "admin-token")
@RestController
@RequestMapping("/api/v1/tenant/call-log")
public class CallLogController {

    private final CallLogQuery callLogQuery;

    public CallLogController(CallLogQuery callLogQuery) {
        this.callLogQuery = callLogQuery;
    }

    @Operation(summary = "按 traceId 查询调用明细",
            description = "返回当时的提问原文、来源、最高分、命中 FAQ、耗时与反馈结论；"
                    + "不是本租户的记录返回 404")
    @GetMapping("/{traceId}")
    public ApiResponse<CallLogQuery.CallLogDetail> byTraceId(@PathVariable String traceId) {
        if (traceId == null || traceId.isBlank() || traceId.length() > 64) {
            throw new BizException(ErrorCode.PARAM_INVALID, "traceId 长度必须在 1–64 之间");
        }
        return ApiResponse.ok(callLogQuery.findByTraceId(TenantContext.requireTenantId(), traceId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "本租户下没有这个 traceId")));
    }
}
