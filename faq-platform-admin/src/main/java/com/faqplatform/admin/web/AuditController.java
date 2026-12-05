package com.faqplatform.admin.web;

import com.faqplatform.core.context.TenantContext;
import com.faqplatform.core.web.ApiResponse;
import com.faqplatform.core.web.PageResult;
import com.faqplatform.statistic.AuditLogQuery;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.time.LocalDate;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 租户侧审计日志：只能看自己租户，可按动作 / 操作人 / 日期区间过滤。
 */
@RestController
@RequestMapping("/api/v1/tenant/audit")
@Tag(name = "租户-审计")
@SecurityRequirement(name = "admin-token")
@Validated
public class AuditController {

    private final AuditLogQuery auditLogQuery;

    public AuditController(AuditLogQuery auditLogQuery) {
        this.auditLogQuery = auditLogQuery;
    }

    /**
     * @param action   动作，取值见 AuditAction；非法值 400
     * @param operator 操作人，子串匹配
     * @param from     起始日期（含），可空
     * @param to       结束日期（含），可空；早于 {@code from} 时 400
     */
    @Operation(summary = "审计日志分页查询（action 非法 400，日期区间闭区间）")
    @GetMapping
    public ApiResponse<PageResult<AuditLogQuery.AuditEntry>> page(
            @RequestParam(defaultValue = "1") @Min(1) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(200) int size,
            @RequestParam(required = false) String action,
            @RequestParam(required = false) String operator,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        AuditLogQuery.checkRange(from, to);
        return ApiResponse.ok(auditLogQuery.page(
                new AuditLogQuery.AuditFilter(TenantContext.requireTenantId(), action, operator, from, to),
                page,
                size));
    }
}
