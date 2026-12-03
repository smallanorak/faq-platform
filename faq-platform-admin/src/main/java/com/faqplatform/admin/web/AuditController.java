package com.faqplatform.admin.web;

import com.faqplatform.core.context.TenantContext;
import com.faqplatform.core.web.ApiResponse;
import com.faqplatform.core.web.PageResult;
import com.faqplatform.statistic.AuditLogQuery;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.RestController;

/**
 * 审计日志查询：谁在什么时候改了哪条 FAQ。
 */
@Tag(name = "租户-审计", description = "操作审计查询")
@SecurityRequirement(name = "admin-token")
@RestController
@RequestMapping("/api/v1/tenant/audit")
public class AuditController {

    private final AuditLogQuery auditLogQuery;

    public AuditController(AuditLogQuery auditLogQuery) {
        this.auditLogQuery = auditLogQuery;
    }

    @Operation(summary = "审计日志分页查询（action 非法 400）")
    @GetMapping
    public ApiResponse<PageResult<AuditLogQuery.AuditEntry>> page(
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size,
            @RequestParam(required = false) String action) {
        return ApiResponse.ok(auditLogQuery.page(TenantContext.requireTenantId(), action, page, size));
    }
}
