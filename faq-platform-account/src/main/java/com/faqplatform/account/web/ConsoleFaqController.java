package com.faqplatform.account.web;

import com.faqplatform.core.exception.BizException;
import com.faqplatform.core.exception.ErrorCode;
import com.faqplatform.core.model.FaqDoc;
import com.faqplatform.core.web.ApiResponse;
import com.faqplatform.core.web.EnumParams;
import com.faqplatform.core.web.PageResult;
import com.faqplatform.faq.service.FaqCategoryService;
import com.faqplatform.faq.service.FaqCommand;
import com.faqplatform.faq.service.FaqService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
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
 * 门户 FAQ 维护：列表、详情、新增、编辑、状态流转与分类。
 *
 * <p>租户只来自会话，不接受 tenantId 入参；状态机与后台管理端共用同一套 {@link FaqService}，
 * 不会出现「门户能直接发布、后台要审核」两套规则。发布仍要求先提交审核。</p>
 */
@Tag(name = "门户-FAQ", description = "FAQ 增删改查与状态流转")
@RestController
@RequestMapping("/api/v1/console/faq")
@ConditionalOnProperty(prefix = "faq.console", name = "enabled", havingValue = "true", matchIfMissing = true)
public class ConsoleFaqController {

    private final FaqService faqService;

    private final FaqCategoryService categoryService;

    public ConsoleFaqController(FaqService faqService, FaqCategoryService categoryService) {
        this.faqService = faqService;
        this.categoryService = categoryService;
    }

    @Operation(summary = "FAQ 分页", description = "status/keyword/categoryId/tag 可组合，keyword 同时匹配问题与答案")
    @GetMapping
    public ApiResponse<PageResult<FaqDoc>> page(
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) Long categoryId,
            @RequestParam(required = false) String tag) {
        return ApiResponse.ok(faqService.page(
                ConsolePrincipal.tenantId(), status, keyword, categoryId, tag, page, size));
    }

    @Operation(summary = "FAQ 详情", description = "含同义词与提交/发布人")
    @GetMapping("/{id}")
    public ApiResponse<Detail> get(@PathVariable Long id) {
        long tenantId = ConsolePrincipal.tenantId();
        FaqDoc doc = faqService.require(tenantId, id);
        return ApiResponse.ok(new Detail(
                doc.withSynonyms(faqService.synonymsOf(tenantId, id)), faqService.statusActors(tenantId, id)));
    }

    @Operation(summary = "分类树", description = "用于筛选项与编辑表单")
    @GetMapping("/categories")
    public ApiResponse<List<FaqCategoryService.CategoryNode>> categories() {
        return ApiResponse.ok(categoryService.tree(ConsolePrincipal.tenantId()));
    }

    @Operation(summary = "新增 FAQ", description = "publish=true 直接发布；门户默认建议存草稿后走审核")
    @PostMapping
    public ApiResponse<Long> create(@Valid @RequestBody FaqRequest request, HttpServletRequest http) {
        return ApiResponse.ok(faqService.create(
                ConsolePrincipal.tenantId(),
                toCommand(request),
                ConsolePrincipal.operator(ConsolePrincipal.userId(http))));
    }

    @Operation(summary = "编辑 FAQ", description = "只改内容，不改状态")
    @PutMapping("/{id}")
    public ApiResponse<Void> update(
            @PathVariable Long id, @Valid @RequestBody FaqRequest request, HttpServletRequest http) {
        faqService.update(
                ConsolePrincipal.tenantId(),
                id,
                toCommand(request),
                ConsolePrincipal.operator(ConsolePrincipal.userId(http)));
        return ApiResponse.ok(null);
    }

    @Operation(summary = "状态流转", description = "DRAFT→PENDING→PUBLISHED，非法流转 409")
    @PostMapping("/{id}/status")
    public ApiResponse<Void> status(@PathVariable Long id, @Valid @RequestBody StatusRequest request, HttpServletRequest http) {
        FaqDoc.Status target = EnumParams.parse(FaqDoc.Status.class, request.status(), "status");
        if (target == null) {
            throw new BizException(ErrorCode.PARAM_INVALID, "status 不能为空");
        }
        faqService.transition(
                ConsolePrincipal.tenantId(), id, target, ConsolePrincipal.operator(ConsolePrincipal.userId(http)));
        return ApiResponse.ok(null);
    }

    @Operation(summary = "删除 FAQ", description = "软删")
    @DeleteMapping("/{id}")
    public ApiResponse<Void> delete(@PathVariable Long id, HttpServletRequest http) {
        faqService.delete(
                ConsolePrincipal.tenantId(), id, ConsolePrincipal.operator(ConsolePrincipal.userId(http)));
        return ApiResponse.ok(null);
    }

    private FaqCommand toCommand(FaqRequest request) {
        FaqDoc.AnswerType type = EnumParams.parse(FaqDoc.AnswerType.class, request.answerType(), "answerType");
        return new FaqCommand(
                request.question(),
                request.answer(),
                type == null ? FaqDoc.AnswerType.TEXT : type,
                request.categoryId(),
                request.tags(),
                request.synonyms(),
                request.weight(),
                request.publish(),
                request.effectiveFrom(),
                request.effectiveTo());
    }

    /**
     * @param answerType    TEXT/MARKDOWN/HTML，默认 TEXT
     * @param publish       仅新增时生效；false 存草稿
     * @param effectiveFrom 生效时间，空表示立即
     * @param effectiveTo   失效时间，空表示长期
     */
    public record FaqRequest(
            @NotBlank(message = "问题不能为空") @Size(max = 500, message = "问题不能超过 500 字") String question,
            @NotBlank(message = "答案不能为空") @Size(max = 20000, message = "答案不能超过 20000 字") String answer,
            String answerType,
            Long categoryId,
            List<String> tags,
            List<String> synonyms,
            Integer weight,
            Boolean publish,
            Instant effectiveFrom,
            Instant effectiveTo) {}

    public record StatusRequest(@NotBlank(message = "status 不能为空") String status) {}

    public record Detail(FaqDoc item, FaqService.StatusActors actors) {}
}
