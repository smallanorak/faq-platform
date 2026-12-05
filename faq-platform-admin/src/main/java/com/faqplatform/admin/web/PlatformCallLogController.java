package com.faqplatform.admin.web;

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
 * 平台侧按 traceId 跨租户反查。
 *
 * <p>客户报障时给的是一个 traceId，平台并不知道它属于哪个租户，所以这里不限定租户，
 * 返回里带上 {@code tenantId} 用于定位。**这是一条能看到租户提问原文的通道**，
 * 与「平台端只能看数字」的旧格局不同，需要靠平台令牌保管与网络边界控制，
 * 不要把 `X-Platform-Token` 发给一线客服以外的角色。</p>
 */
@Tag(name = "平台-排障", description = "按 traceId 跨租户反查问答明细")
@SecurityRequirement(name = "platform-token")
@RestController
@RequestMapping("/api/v1/platform/call-log")
public class PlatformCallLogController {

    private final CallLogQuery callLogQuery;

    public PlatformCallLogController(CallLogQuery callLogQuery) {
        this.callLogQuery = callLogQuery;
    }

    @Operation(summary = "按 traceId 跨租户查询调用明细", description = "不限定租户，返回里带 tenantId；找不到返回 404")
    @GetMapping("/{traceId}")
    public ApiResponse<CallLogQuery.CallLogDetail> byTraceId(@PathVariable String traceId) {
        if (traceId == null || traceId.isBlank() || traceId.length() > 64) {
            throw new BizException(ErrorCode.PARAM_INVALID, "traceId 长度必须在 1–64 之间");
        }
        return ApiResponse.ok(callLogQuery
                .findByTraceId(traceId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "没有这个 traceId")));
    }
}
