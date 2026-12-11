package com.faqplatform.account.web;

import com.faqplatform.core.context.TenantContext;
import com.faqplatform.core.web.ApiResponse;
import com.faqplatform.filter.sensitive.SensitiveWordAdminService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 管理台敏感词只读视图：平台内置词库与本租户自建词。
 *
 * <p>此前平台内置词（tenant_id = 0）只有门户的「模板统计」暴露类别与条数，
 * 管理台看不到具体覆盖了哪些词，运营排查误杀时无从下手。
 * 这里补一套只读查询，写操作仍只走门户 {@code ConsoleSensitiveWordController}，
 * 避免两处入口对同一张表各管一半。</p>
 */
@Tag(name = "管理台-敏感词", description = "平台内置词库与本租户词条的只读查询")
@SecurityRequirement(name = "admin-token")
@RestController
@RequestMapping("/api/v1/tenant/sensitive-words")
public class TenantSensitiveWordController {

    private final SensitiveWordAdminService service;

    public TenantSensitiveWordController(SensitiveWordAdminService service) {
        this.service = service;
    }

    @Operation(
            summary = "词条分页",
            description = "scope=builtin 看平台内置词（只读），scope=mine 看本租户自建词；默认 builtin")
    @GetMapping
    public ApiResponse<SensitiveWordAdminService.Page> list(
            @RequestParam(defaultValue = "builtin") String scope,
            @RequestParam(required = false) String category,
            @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        long tenantId = TenantContext.requireTenantId();
        if ("mine".equalsIgnoreCase(scope)) {
            return ApiResponse.ok(service.list(tenantId, category, keyword, page, size));
        }
        return ApiResponse.ok(service.listPlatform(category, keyword, page, size));
    }

    @Operation(summary = "词库概况", description = "平台内置总量与类别分布、本租户自建量、当前生效量")
    @GetMapping("/summary")
    public ApiResponse<SensitiveWordAdminService.SummaryView> summary() {
        return ApiResponse.ok(service.summary(TenantContext.requireTenantId()));
    }
}