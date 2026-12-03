package com.faqplatform.admin.web;

import com.faqplatform.core.context.TenantContext;
import com.faqplatform.core.context.TenantInfo;
import com.faqplatform.core.exception.BizException;
import com.faqplatform.core.exception.ErrorCode;
import com.faqplatform.core.model.FaqDoc;
import com.faqplatform.core.web.ApiResponse;
import com.faqplatform.core.web.EnumParams;
import com.faqplatform.core.web.PageResult;
import com.faqplatform.faq.service.FaqCommand;
import com.faqplatform.faq.service.FaqImportExportService;
import com.faqplatform.faq.service.FaqService;
import com.faqplatform.faq.service.FaqVersionService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;

/**
 * 租户管理员 FAQ 维护接口。租户来自管理端令牌绑定的身份，不接受客户端传入的租户号。
 * <p>状态流转统一入口是 {@code POST /{id}/status}，publish/offline/submit 等为语义化快捷方式，
 * 全部经过同一个状态机，非法流转返回 409。</p>
 */
@Tag(name = "租户-FAQ", description = "FAQ 增删改查、状态流转、版本与导入导出")
@SecurityRequirement(name = "admin-token")
@RestController
@RequestMapping("/api/v1/tenant/faq")
public class FaqAdminController {

    private final FaqService faqService;
    private final FaqImportExportService importExportService;

    public FaqAdminController(FaqService faqService, FaqImportExportService importExportService) {
        this.faqService = faqService;
        this.importExportService = importExportService;
    }

    @Operation(summary = "分页查询 FAQ",
            description = "status / keyword / categoryId 均为可选，可组合；keyword 同时匹配问题与答案；非法枚举返回 400")
    @GetMapping
    public ApiResponse<PageResult<FaqDoc>> page(@RequestParam(defaultValue = "1") int page,
                                                @RequestParam(defaultValue = "20") int size,
                                                @RequestParam(required = false) String status,
                                                @RequestParam(required = false) String keyword,
                                                @RequestParam(required = false) Long categoryId) {
        return ApiResponse.ok(faqService.page(TenantContext.requireTenantId(), status, keyword, categoryId, page, size));
    }

    @Operation(summary = "查询单条 FAQ（含同义词）")
    @GetMapping("/{id}")
    public ApiResponse<FaqDoc> get(@PathVariable Long id) {
        Long tenantId = TenantContext.requireTenantId();
        FaqDoc doc = faqService.require(tenantId, id);
        return ApiResponse.ok(doc.withSynonyms(faqService.synonymsOf(tenantId, id)));
    }

    @Operation(summary = "新增 FAQ", description = "publish=true 时直接发布并生成首个版本快照")
    @PostMapping
    public ApiResponse<Long> create(@Valid @RequestBody FaqRequest request) {
        return ApiResponse.ok(faqService.create(TenantContext.requireTenantId(), toCommand(request), operator()));
    }

    @Operation(summary = "编辑 FAQ 内容", description = "不改变发布状态，发布必须走状态接口")
    @PutMapping("/{id}")
    public ApiResponse<Void> update(@PathVariable Long id, @Valid @RequestBody FaqRequest request) {
        faqService.update(TenantContext.requireTenantId(), id, toCommand(request), operator());
        return ApiResponse.ok(null);
    }

    @Operation(summary = "删除 FAQ（软删）")
    @DeleteMapping("/{id}")
    public ApiResponse<Void> delete(@PathVariable Long id) {
        faqService.delete(TenantContext.requireTenantId(), id, operator());
        return ApiResponse.ok(null);
    }

    @Operation(summary = "状态流转", description = "统一入口，非法流转返回 409")
    @PostMapping("/{id}/status")
    public ApiResponse<Void> changeStatus(@PathVariable Long id, @Valid @RequestBody StatusRequest request) {
        faqService.transition(TenantContext.requireTenantId(), id, parseStatus(request.status()), operator());
        return ApiResponse.ok(null);
    }

    @Operation(summary = "提交审核", description = "DRAFT → PENDING")
    @PostMapping("/{id}/submit")
    public ApiResponse<Void> submit(@PathVariable Long id) {
        faqService.transition(TenantContext.requireTenantId(), id, FaqDoc.Status.PENDING, operator());
        return ApiResponse.ok(null);
    }

    @Operation(summary = "发布", description = "PENDING/OFFLINE → PUBLISHED，同时生成版本快照")
    @PostMapping("/{id}/publish")
    public ApiResponse<Void> publish(@PathVariable Long id) {
        faqService.transition(TenantContext.requireTenantId(), id, FaqDoc.Status.PUBLISHED, operator());
        return ApiResponse.ok(null);
    }

    @Operation(summary = "下线", description = "PUBLISHED → OFFLINE")
    @PostMapping("/{id}/offline")
    public ApiResponse<Void> offline(@PathVariable Long id) {
        faqService.transition(TenantContext.requireTenantId(), id, FaqDoc.Status.OFFLINE, operator());
        return ApiResponse.ok(null);
    }

    @Operation(summary = "驳回", description = "PENDING → DRAFT")
    @PostMapping("/{id}/reject")
    public ApiResponse<Void> reject(@PathVariable Long id) {
        faqService.transition(TenantContext.requireTenantId(), id, FaqDoc.Status.DRAFT, operator());
        return ApiResponse.ok(null);
    }

    @Operation(summary = "版本列表")
    @GetMapping("/{id}/versions")
    public ApiResponse<List<FaqVersionService.VersionView>> versions(@PathVariable Long id,
                                                                    @RequestParam(defaultValue = "20") int limit) {
        return ApiResponse.ok(faqService.versions(TenantContext.requireTenantId(), id, limit));
    }

    @Operation(summary = "查询指定版本")
    @GetMapping("/{id}/versions/{version}")
    public ApiResponse<FaqVersionService.VersionView> version(@PathVariable Long id, @PathVariable int version) {
        return ApiResponse.ok(faqService.version(TenantContext.requireTenantId(), id, version));
    }

    @Operation(summary = "版本差异", description = "仅比较内容字段，状态与版本号不参与")
    @GetMapping("/{id}/diff")
    public ApiResponse<List<FaqService.FieldDiff>> diff(@PathVariable Long id,
                                                        @RequestParam int from,
                                                        @RequestParam int to) {
        return ApiResponse.ok(faqService.diff(TenantContext.requireTenantId(), id, from, to));
    }

    @Operation(summary = "回滚到指定版本", description = "内容整体恢复并置为已发布，同时记录新版本")
    @PostMapping("/{id}/rollback")
    public ApiResponse<Void> rollback(@PathVariable Long id, @Valid @RequestBody RollbackRequest request) {
        faqService.rollback(TenantContext.requireTenantId(), id, request.version(), operator());
        return ApiResponse.ok(null);
    }

    @Operation(summary = "导出 CSV", description = "带 UTF-8 BOM；文件名包含租户 ID，多租户同时下载不会互相覆盖")
    @GetMapping("/export")
    public ResponseEntity<byte[]> export() {
        Long tenantId = TenantContext.requireTenantId();
        String csv = importExportService.export(tenantId);
        String filename = "faq-" + tenantId + "-" + LocalDate.now() + ".csv";
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(new MediaType("text", "csv", StandardCharsets.UTF_8));
        headers.setContentDisposition(ContentDisposition.attachment().filename(filename).build());
        return ResponseEntity.ok().headers(headers).body(csv.getBytes(StandardCharsets.UTF_8));
    }

    @Operation(summary = "导入 CSV", description = "dryRun=true 只返回校验结果；写入前先做配额预检")
    @PostMapping(value = "/import", consumes = MediaType.TEXT_PLAIN_VALUE)
    public ApiResponse<FaqImportExportService.ImportReport> importCsv(
            @RequestBody String csv, @RequestParam(defaultValue = "true") boolean dryRun) {
        return ApiResponse.ok(importExportService.importCsv(
                TenantContext.requireTenantId(), csv, dryRun, operator()));
    }

    private String operator() {
        TenantInfo info = TenantContext.get();
        return info == null || info.appId() == null ? "admin" : info.appId();
    }

    private FaqCommand toCommand(FaqRequest request) {
        return new FaqCommand(request.question(), request.answer(), parseAnswerType(request.answerType()),
                request.categoryId(), request.tags(), request.synonyms(), request.weight(), request.publish());
    }

    private FaqDoc.AnswerType parseAnswerType(String value) {
        FaqDoc.AnswerType type = EnumParams.parse(FaqDoc.AnswerType.class, value, "answerType");
        return type == null ? FaqDoc.AnswerType.TEXT : type;
    }

    private FaqDoc.Status parseStatus(String value) {
        FaqDoc.Status status = EnumParams.parse(FaqDoc.Status.class, value, "status");
        if (status == null) {
            throw new BizException(ErrorCode.PARAM_INVALID, "status 不能为空");
        }
        return status;
    }
}
