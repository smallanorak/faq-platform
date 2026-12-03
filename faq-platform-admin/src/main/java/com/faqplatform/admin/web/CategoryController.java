package com.faqplatform.admin.web;

import com.faqplatform.core.context.TenantContext;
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
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 租户管理员 FAQ 分类接口。
 */
@RestController
@RequestMapping("/api/v1/tenant/category")
public class CategoryController {

    private final FaqCategoryService categoryService;

    public CategoryController(FaqCategoryService categoryService) {
        this.categoryService = categoryService;
    }

    @GetMapping
    public ApiResponse<List<FaqCategoryService.CategoryView>> list() {
        return ApiResponse.ok(categoryService.list(TenantContext.requireTenantId()));
    }

    @GetMapping("/tree")
    public ApiResponse<List<FaqCategoryService.CategoryNode>> tree() {
        return ApiResponse.ok(categoryService.tree(TenantContext.requireTenantId()));
    }

    @PostMapping
    public ApiResponse<Long> create(@Valid @RequestBody CategoryRequest request) {
        return ApiResponse.ok(categoryService.create(TenantContext.requireTenantId(),
                request.parentId(), request.name(), request.sortNo()));
    }

    @PutMapping("/{id}")
    public ApiResponse<Void> update(@PathVariable Long id, @Valid @RequestBody CategoryRequest request) {
        categoryService.update(TenantContext.requireTenantId(), id,
                request.parentId(), request.name(), request.sortNo());
        return ApiResponse.ok(null);
    }

    @DeleteMapping("/{id}")
    public ApiResponse<Void> delete(@PathVariable Long id) {
        categoryService.delete(TenantContext.requireTenantId(), id);
        return ApiResponse.ok(null);
    }
}
