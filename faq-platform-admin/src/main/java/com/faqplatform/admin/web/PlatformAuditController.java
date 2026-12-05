package com.faqplatform.admin.web;

import com.faqplatform.core.web.ApiResponse;
import com.faqplatform.core.web.PageResult;
import com.faqplatform.statistic.AuditLogQuery;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.validation.annotation.Validated;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;

/**
 * 平台端跨租户审计检索（{@code X-Platform-Token}）。
 *
 * <p>租户侧只能查自己（{@code /api/v1/tenant/audit}），平台侧要能回答「某个租户最近被谁改了什么」、
 * 「这个操作人今天在哪些租户上动过数据」这类治理问题，因此需要按租户、动作、操作人、日期组合过滤。</p>
 *
 * <p>租户号省略即查全部租户，这是平台令牌才有的权限；租户令牌打不到这个路径前缀。</p>
 */
@Tag(name = "平台-审计检索", description = "跨租户审计日志检索")
@SecurityRequirement(name = "platform-token")
@RestController
@RequestMapping("/api/v1/platform/audit")
@Validated
public class PlatformAuditController {

    private final AuditLogQuery auditLogQuery;

    public PlatformAuditController(AuditLogQuery auditLogQuery) {
        this.auditLogQuery = auditLogQuery;
    }

    @Operation(summary = "跨租户审计检索",
            description = "tenantId 省略表示全部租户；operator 子串匹配；from/to 为日期（含首尾）；action 非法值 400")
    @GetMapping
    public ApiResponse<PageResult<AuditLogQuery.AuditEntry>> page(
            @RequestParam(required = false) Long tenantId,
            @RequestParam(required = false) String action,
            @RequestParam(required = false) String operator,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(defaultValue = "1") @Min(1) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(200) int size) {
        AuditLogQuery.checkRange(from, to);
        return ApiResponse.ok(auditLogQuery.pageCross(
                new AuditLogQuery.AuditFilter(tenantId, action, operator, from, to), page, size));
    }
}
