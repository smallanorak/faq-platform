package com.faqplatform.billing.web;

import com.faqplatform.billing.service.PlanAdminService;
import com.faqplatform.core.web.ApiResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 平台-套餐规则：运营调整额度、单价与展示状态。
 *
 * <p>路径在 {@code /api/v1/platform/*} 下，由 {@code PlatformAuthFilter} 统一校验平台令牌。</p>
 */
@Tag(name = "平台-套餐规则", description = "套餐额度、单价、QPS/FAQ 上限与启停")
@SecurityRequirement(name = "platform-token")
@RestController
@RequestMapping("/api/v1/platform/plan")
public class PlatformPlanController {

    private final PlanAdminService planAdminService;

    public PlatformPlanController(PlanAdminService planAdminService) {
        this.planAdminService = planAdminService;
    }

    @Operation(summary = "套餐列表", description = "含停用套餐，按 sortNo 升序")
    @GetMapping
    public ApiResponse<List<PlanAdminService.PlanAdminView>> list() {
        return ApiResponse.ok(planAdminService.list());
    }

    @Operation(summary = "新建套餐", description = "code 全局唯一，创建后不可修改")
    @PostMapping
    public ApiResponse<PlanAdminService.PlanAdminView> create(
            @RequestBody PlanAdminService.PlanRequest request) {
        return ApiResponse.ok(planAdminService.create(request));
    }

    @Operation(summary = "更新套餐", description = "编码不可改；更新后同步存量租户的 QPS/FAQ 上限")
    @PutMapping("/{code}")
    public ApiResponse<PlanAdminService.PlanAdminView> update(
            @PathVariable String code, @RequestBody PlanAdminService.PlanRequest request) {
        return ApiResponse.ok(planAdminService.update(code, request));
    }
}
