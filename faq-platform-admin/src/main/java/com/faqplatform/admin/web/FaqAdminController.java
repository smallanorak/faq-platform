package com.faqplatform.admin.web;

import com.faqplatform.core.context.TenantContext;
import com.faqplatform.core.exception.BizException;
import com.faqplatform.core.exception.ErrorCode;
import com.faqplatform.core.model.FaqDoc;
import com.faqplatform.core.web.ApiResponse;
import com.faqplatform.core.web.PageResult;
import com.faqplatform.faq.service.FaqCommand;
import com.faqplatform.faq.service.FaqService;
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

/**
 * 租户管理员 FAQ 维护接口。租户来自登录态（当前由租户请求头过滤器注入）。
 */
@RestController
@RequestMapping("/api/tenant/faq")
public class FaqAdminController {

    private final FaqService faqService;

    public FaqAdminController(FaqService faqService) {
        this.faqService = faqService;
    }

    @GetMapping
    public ApiResponse<PageResult<FaqDoc>> page(@RequestParam(defaultValue = "1") int page,
                                                @RequestParam(defaultValue = "20") int size,
                                                @RequestParam(required = false) String status) {
        return ApiResponse.ok(faqService.page(TenantContext.requireTenantId(), status, page, size));
    }

    @GetMapping("/{id}")
    public ApiResponse<FaqDoc> get(@PathVariable Long id) {
        return ApiResponse.ok(faqService.require(TenantContext.requireTenantId(), id));
    }

    @PostMapping
    public ApiResponse<Long> create(@Valid @RequestBody FaqRequest request) {
        return ApiResponse.ok(faqService.create(TenantContext.requireTenantId(), toCommand(request), null));
    }

    @PutMapping("/{id}")
    public ApiResponse<Void> update(@PathVariable Long id, @Valid @RequestBody FaqRequest request) {
        faqService.update(TenantContext.requireTenantId(), id, toCommand(request));
        return ApiResponse.ok(null);
    }

    @PostMapping("/{id}/publish")
    public ApiResponse<Void> publish(@PathVariable Long id) {
        faqService.changeStatus(TenantContext.requireTenantId(), id, FaqDoc.Status.PUBLISHED);
        return ApiResponse.ok(null);
    }

    @PostMapping("/{id}/offline")
    public ApiResponse<Void> offline(@PathVariable Long id) {
        faqService.changeStatus(TenantContext.requireTenantId(), id, FaqDoc.Status.OFFLINE);
        return ApiResponse.ok(null);
    }

    @DeleteMapping("/{id}")
    public ApiResponse<Void> delete(@PathVariable Long id) {
        faqService.delete(TenantContext.requireTenantId(), id);
        return ApiResponse.ok(null);
    }

    private FaqCommand toCommand(FaqRequest request) {
        return new FaqCommand(request.question(), request.answer(), parseAnswerType(request.answerType()),
                request.categoryId(), request.tags(), request.synonyms(), request.weight(), request.publish());
    }

    private FaqDoc.AnswerType parseAnswerType(String value) {
        if (value == null || value.isBlank()) {
            return FaqDoc.AnswerType.TEXT;
        }
        try {
            return FaqDoc.AnswerType.valueOf(value.trim().toUpperCase());
        } catch (IllegalArgumentException ex) {
            throw new BizException(ErrorCode.PARAM_INVALID, "answerType 仅支持 TEXT/MARKDOWN/LINK");
        }
    }
}
