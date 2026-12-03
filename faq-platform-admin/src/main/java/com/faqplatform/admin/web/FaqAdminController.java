package com.faqplatform.admin.web;

import com.faqplatform.core.context.TenantContext;
import com.faqplatform.core.context.TenantInfo;
import com.faqplatform.core.exception.BizException;
import com.faqplatform.core.exception.ErrorCode;
import com.faqplatform.core.model.FaqDoc;
import com.faqplatform.core.web.ApiResponse;
import com.faqplatform.core.web.PageResult;
import com.faqplatform.faq.service.FaqCommand;
import com.faqplatform.faq.service.FaqImportExportService;
import com.faqplatform.faq.service.FaqService;
import com.faqplatform.faq.service.FaqVersionService;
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
@RestController
@RequestMapping("/api/v1/tenant/faq")
public class FaqAdminController {

    private final FaqService faqService;
    private final FaqImportExportService importExportService;

    public FaqAdminController(FaqService faqService, FaqImportExportService importExportService) {
        this.faqService = faqService;
        this.importExportService = importExportService;
    }

    @GetMapping
    public ApiResponse<PageResult<FaqDoc>> page(@RequestParam(defaultValue = "1") int page,
                                                @RequestParam(defaultValue = "20") int size,
                                                @RequestParam(required = false) String status) {
        return ApiResponse.ok(faqService.page(TenantContext.requireTenantId(), status, page, size));
    }

    @GetMapping("/{id}")
    public ApiResponse<FaqDoc> get(@PathVariable Long id) {
        Long tenantId = TenantContext.requireTenantId();
        FaqDoc doc = faqService.require(tenantId, id);
        return ApiResponse.ok(doc.withSynonyms(faqService.synonymsOf(tenantId, id)));
    }

    @PostMapping
    public ApiResponse<Long> create(@Valid @RequestBody FaqRequest request) {
        return ApiResponse.ok(faqService.create(TenantContext.requireTenantId(), toCommand(request), operator()));
    }

    @PutMapping("/{id}")
    public ApiResponse<Void> update(@PathVariable Long id, @Valid @RequestBody FaqRequest request) {
        faqService.update(TenantContext.requireTenantId(), id, toCommand(request), operator());
        return ApiResponse.ok(null);
    }

    @DeleteMapping("/{id}")
    public ApiResponse<Void> delete(@PathVariable Long id) {
        faqService.delete(TenantContext.requireTenantId(), id, operator());
        return ApiResponse.ok(null);
    }

    /** 统一状态流转入口。 */
    @PostMapping("/{id}/status")
    public ApiResponse<Void> changeStatus(@PathVariable Long id, @Valid @RequestBody StatusRequest request) {
        faqService.transition(TenantContext.requireTenantId(), id, parseStatus(request.status()), operator());
        return ApiResponse.ok(null);
    }

    @PostMapping("/{id}/submit")
    public ApiResponse<Void> submit(@PathVariable Long id) {
        faqService.transition(TenantContext.requireTenantId(), id, FaqDoc.Status.PENDING, operator());
        return ApiResponse.ok(null);
    }

    @PostMapping("/{id}/publish")
    public ApiResponse<Void> publish(@PathVariable Long id) {
        faqService.transition(TenantContext.requireTenantId(), id, FaqDoc.Status.PUBLISHED, operator());
        return ApiResponse.ok(null);
    }

    @PostMapping("/{id}/offline")
    public ApiResponse<Void> offline(@PathVariable Long id) {
        faqService.transition(TenantContext.requireTenantId(), id, FaqDoc.Status.OFFLINE, operator());
        return ApiResponse.ok(null);
    }

    @PostMapping("/{id}/reject")
    public ApiResponse<Void> reject(@PathVariable Long id) {
        faqService.transition(TenantContext.requireTenantId(), id, FaqDoc.Status.DRAFT, operator());
        return ApiResponse.ok(null);
    }

    @GetMapping("/{id}/versions")
    public ApiResponse<List<FaqVersionService.VersionView>> versions(@PathVariable Long id,
                                                                    @RequestParam(defaultValue = "20") int limit) {
        return ApiResponse.ok(faqService.versions(TenantContext.requireTenantId(), id, limit));
    }

    @GetMapping("/{id}/versions/{version}")
    public ApiResponse<FaqVersionService.VersionView> version(@PathVariable Long id, @PathVariable int version) {
        return ApiResponse.ok(faqService.version(TenantContext.requireTenantId(), id, version));
    }

    @GetMapping("/{id}/diff")
    public ApiResponse<List<FaqService.FieldDiff>> diff(@PathVariable Long id,
                                                        @RequestParam int from,
                                                        @RequestParam int to) {
        return ApiResponse.ok(faqService.diff(TenantContext.requireTenantId(), id, from, to));
    }

    @PostMapping("/{id}/rollback")
    public ApiResponse<Void> rollback(@PathVariable Long id, @Valid @RequestBody RollbackRequest request) {
        faqService.rollback(TenantContext.requireTenantId(), id, request.version(), operator());
        return ApiResponse.ok(null);
    }

    /** 导出全量 CSV。 */
    @GetMapping("/export")
    public ResponseEntity<byte[]> export() {
        String csv = importExportService.export(TenantContext.requireTenantId());
        String filename = "faq-" + LocalDate.now() + ".csv";
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(new MediaType("text", "csv", StandardCharsets.UTF_8));
        headers.setContentDisposition(ContentDisposition.attachment().filename(filename).build());
        return ResponseEntity.ok().headers(headers).body(csv.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * 导入 CSV。dryRun=true 时只返回校验结果，不落库。
     */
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
        if (value == null || value.isBlank()) {
            return FaqDoc.AnswerType.TEXT;
        }
        try {
            return FaqDoc.AnswerType.valueOf(value.trim().toUpperCase());
        } catch (IllegalArgumentException ex) {
            throw new BizException(ErrorCode.PARAM_INVALID, "answerType 仅支持 TEXT/MARKDOWN/LINK");
        }
    }

    private FaqDoc.Status parseStatus(String value) {
        try {
            return FaqDoc.Status.valueOf(value.trim().toUpperCase());
        } catch (RuntimeException ex) {
            throw new BizException(ErrorCode.PARAM_INVALID, "status 仅支持 DRAFT/PENDING/PUBLISHED/OFFLINE");
        }
    }
}
