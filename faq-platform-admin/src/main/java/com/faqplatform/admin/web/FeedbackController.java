package com.faqplatform.admin.web;

import com.faqplatform.core.context.TenantContext;
import com.faqplatform.core.context.TenantInfo;
import com.faqplatform.core.web.ApiResponse;
import com.faqplatform.faq.service.FaqImportExportService;
import com.faqplatform.statistic.FeedbackTodoQuery;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 反馈闭环：把未命中的问题与负反馈收敛成待办，并支持一键转 FAQ 草稿。
 */
@Tag(name = "租户-反馈", description = "负反馈待办与转 FAQ")
@SecurityRequirement(name = "admin-token")
@RestController
@RequestMapping("/api/v1/tenant/feedback")
public class FeedbackController {

    private final FeedbackTodoQuery todoQuery;
    private final FaqImportExportService importExportService;

    public FeedbackController(FeedbackTodoQuery todoQuery, FaqImportExportService importExportService) {
        this.todoQuery = todoQuery;
        this.importExportService = importExportService;
    }

    @Operation(summary = "负反馈与未命中待办")
    @GetMapping("/todo")
    public ApiResponse<TodoView> todo(@RequestParam(defaultValue = "7") int days,
                                     @RequestParam(defaultValue = "20") int limit) {
        Long tenantId = TenantContext.requireTenantId();
        return ApiResponse.ok(new TodoView(todoQuery.missed(tenantId, days, limit),
                todoQuery.negative(tenantId, days, limit)));
    }

    /** 把一条未命中问题转成 FAQ 草稿，运营补充答案后走发布流程。 */
    @Operation(summary = "把反馈问题一键转草稿")
    @PostMapping("/draft")
    public ApiResponse<Long> draft(@Valid @RequestBody DraftRequest request) {
        TenantInfo info = TenantContext.get();
        String operator = info == null || info.appId() == null ? "admin" : info.appId();
        return ApiResponse.ok(importExportService.draftFromQuestion(
                TenantContext.requireTenantId(), request.question(), operator));
    }

    /** 待办视图：未命中问题与负反馈明细，days 为实际生效窗口。 */
    public record TodoView(List<FeedbackTodoQuery.MissedItem> missed,
                           List<FeedbackTodoQuery.NegativeItem> negative) {
    }

    /** 把一条反馈问题转成 FAQ 草稿的请求体。 */
    public record DraftRequest(@NotBlank(message = "不能为空") String question) {
    }
}
