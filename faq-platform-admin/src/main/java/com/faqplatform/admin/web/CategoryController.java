package com.faqplatform.admin.web;

import com.faqplatform.core.context.TenantContext;
import com.faqplatform.core.context.TenantInfo;
import com.faqplatform.core.web.ApiResponse;
import com.faqplatform.faq.service.FaqCategoryService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 租户管理员 FAQ 分类接口。
 */
@Tag(name = "租户-分类", description = "FAQ 分类树维护")
@SecurityRequirement(name = "admin-token")
@RestController
@RequestMapping("/api/v1/tenant/category")
public class CategoryController {

    private final FaqCategoryService categoryService;

    public CategoryController(FaqCategoryService categoryService) {
        this.categoryService = categoryService;
    }

    @Operation(summary = "分类列表（扁平，含 parentId）")
    @GetMapping
    public ApiResponse<List<FaqCategoryService.CategoryView>> list() {
        return ApiResponse.ok(categoryService.list(TenantContext.requireTenantId()));
    }

    @Operation(summary = "分类树")
    @GetMapping("/tree")
    public ApiResponse<List<FaqCategoryService.CategoryNode>> tree() {
        return ApiResponse.ok(categoryService.tree(TenantContext.requireTenantId()));
    }

    @Operation(summary = "新增分类")
    @PostMapping
    public ApiResponse<Long> create(@Valid @RequestBody CategoryRequest request) {
        return ApiResponse.ok(categoryService.create(TenantContext.requireTenantId(),
                request.parentId(), request.name(), request.sortNo(), operator()));
    }

    @Operation(summary = "编辑分类")
    @PutMapping("/{id}")
    public ApiResponse<Void> update(@PathVariable Long id, @Valid @RequestBody CategoryRequest request) {
        categoryService.update(TenantContext.requireTenantId(), id,
                request.parentId(), request.name(), request.sortNo(), operator());
        return ApiResponse.ok(null);
    }

    @Operation(summary = "删除分类（软删，需无子分类且无 FAQ 引用）")
    @DeleteMapping("/{id}")
    public ApiResponse<Void> delete(@PathVariable Long id) {
        categoryService.delete(TenantContext.requireTenantId(), id, operator());
        return ApiResponse.ok(null);
    }

    /** 操作人取自令牌名（AdminAuthFilter 写入 appId），缺省回落 admin。 */
    private String operator() {
        TenantInfo info = TenantContext.get();
        return info == null || info.appId() == null ? "admin" : info.appId();
    }
}
