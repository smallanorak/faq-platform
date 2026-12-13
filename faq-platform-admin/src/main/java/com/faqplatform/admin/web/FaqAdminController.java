package com.faqplatform.admin.web;

import com.faqplatform.core.context.TenantContext;
import com.faqplatform.core.context.TenantInfo;
import com.faqplatform.core.exception.BizException;
import com.faqplatform.core.exception.ErrorCode;
import com.faqplatform.core.model.FaqDoc;
import com.faqplatform.core.web.ApiResponse;
import com.faqplatform.core.web.EnumParams;
import com.faqplatform.core.web.PageResult;
import com.faqplatform.faq.service.FaqBatchService;
import com.faqplatform.faq.service.FaqCommand;
import com.faqplatform.faq.service.FaqDocumentService;
import com.faqplatform.faq.service.FaqImportExportService;
import com.faqplatform.faq.service.FaqService;
import com.faqplatform.faq.service.FaqVersionService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/**
 * 租户管理员 FAQ 维护接口。租户来自管理端令牌绑定的身份，不接受客户端传入的租户号。
 * <p>状态流转统一入口是 {@code POST /{id}/status}，publish/offline/submit 等为语义化快捷方式，
 * 全部经过同一个状态机，非法流转返回 409。</p>
 */
@Tag(name = "租户-FAQ", description = "FAQ 增删改查、状态流转、版本与导入导出")
@SecurityRequirement(name = "admin-token")
@RestController
@RequestMapping("/api/v1/tenant/faq")
@Validated
public class FaqAdminController {

    private final FaqService faqService;
    private final FaqImportExportService importExportService;
    private final FaqBatchService batchService;
    private final FaqDocumentService documentService;

    public FaqAdminController(
            FaqService faqService,
            FaqImportExportService importExportService,
            FaqBatchService batchService,
            FaqDocumentService documentService) {
        this.faqService = faqService;
        this.importExportService = importExportService;
        this.batchService = batchService;
        this.documentService = documentService;
    }

    @Operation(
            summary = "分页查询 FAQ",
            description =
                    "status / keyword / categoryId / tag 均为可选，可组合；keyword 同时匹配问题与答案；" + "tag 按逗号分隔标签的边界匹配；非法枚举返回 400")
    @GetMapping
    public ApiResponse<PageResult<FaqDoc>> page(
            @RequestParam(defaultValue = "1") @Min(1) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(200) int size,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) Long categoryId,
            @RequestParam(required = false) String tag) {
        return ApiResponse.ok(
                faqService.page(TenantContext.requireTenantId(), status, keyword, categoryId, tag, page, size));
    }

    @Operation(summary = "标签云", description = "本租户全部标签及使用条数，按使用次数倒序")
    @GetMapping("/tags")
    public ApiResponse<List<FaqService.TagCount>> tags() {
        return ApiResponse.ok(faqService.tags(TenantContext.requireTenantId()));
    }

    @Operation(summary = "批量状态流转", description = "逐条走同一状态机，部分失败不回滚已成功条目；返回成功数与失败明细")
    @PostMapping("/batch/status")
    public ApiResponse<FaqBatchService.BatchResult> batchStatus(@Valid @RequestBody BatchStatusRequest request) {
        return ApiResponse.ok(batchService.changeStatus(
                TenantContext.requireTenantId(), request.ids(), parseStatus(request.status()), operator()));
    }

    @Operation(summary = "批量打标签", description = "mode=ADD/REMOVE/REPLACE，默认 ADD；内容未变化的条目不写库")
    @PostMapping("/batch/tags")
    public ApiResponse<FaqBatchService.BatchResult> batchTags(@Valid @RequestBody BatchTagRequest request) {
        return ApiResponse.ok(batchService.tag(
                TenantContext.requireTenantId(),
                request.ids(),
                request.tags(),
                parseTagMode(request.mode()),
                operator()));
    }

    @Operation(summary = "查询单条 FAQ（含同义词与最近提交/发布人）")
    @GetMapping("/{id}")
    public ApiResponse<FaqDetail> get(@PathVariable Long id) {
        Long tenantId = TenantContext.requireTenantId();
        FaqDoc doc = faqService.require(tenantId, id);
        return ApiResponse.ok(FaqDetail.of(
                doc.withSynonyms(faqService.synonymsOf(tenantId, id)), faqService.statusActors(tenantId, id)));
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
    public ApiResponse<List<FaqVersionService.VersionView>> versions(
            @PathVariable Long id, @RequestParam(defaultValue = "20") int limit) {
        return ApiResponse.ok(faqService.versions(TenantContext.requireTenantId(), id, limit));
    }

    @Operation(summary = "查询指定版本")
    @GetMapping("/{id}/versions/{version}")
    public ApiResponse<FaqVersionService.VersionView> version(@PathVariable Long id, @PathVariable int version) {
        return ApiResponse.ok(faqService.version(TenantContext.requireTenantId(), id, version));
    }

    @Operation(summary = "版本差异", description = "仅比较内容字段，状态与版本号不参与")
    @GetMapping("/{id}/diff")
    public ApiResponse<List<FaqService.FieldDiff>> diff(
            @PathVariable Long id, @RequestParam int from, @RequestParam int to) {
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
        headers.setContentDisposition(
                ContentDisposition.attachment().filename(filename).build());
        return ResponseEntity.ok().headers(headers).body(csv.getBytes(StandardCharsets.UTF_8));
    }

    @Operation(summary = "下载导入模板", description = "format=csv 为多列表格，format=txt 为每行「问题|答案」；模板只含表头与 # 注释行，导入得 0 条")
    @GetMapping("/import-template")
    public ResponseEntity<byte[]> importTemplate(@RequestParam(defaultValue = "csv") String format) {
        boolean txt = "txt".equalsIgnoreCase(format);
        String content = txt ? importExportService.importTemplateTxt() : importExportService.importTemplate();
        String filename = txt ? "faq-import-template.txt" : "faq-import-template.csv";
        return attachment(filename, content, txt ? MediaType.TEXT_PLAIN : MediaType.parseMediaType("text/csv"));
    }

    @Operation(summary = "导入 FAQ", description = "format=csv（默认）按表头解析，format=txt 按每行「问题|答案」解析；dryRun=true 只返回校验结果")
    @PostMapping(value = "/import", consumes = MediaType.TEXT_PLAIN_VALUE)
    public ApiResponse<FaqImportExportService.ImportReport> importCsv(
            @RequestBody String text,
            @RequestParam(defaultValue = "true") boolean dryRun,
            @RequestParam(defaultValue = "csv") String format) {
        Long tenantId = TenantContext.requireTenantId();
        return ApiResponse.ok(
                "txt".equalsIgnoreCase(format)
                        ? importExportService.importTxt(tenantId, text, dryRun, operator())
                        : importExportService.importCsv(tenantId, text, dryRun, operator()));
    }

    @Operation(summary = "查询关联问题", description = "命中 FAQ 后可推荐的相关问题，按维护顺序返回")
    @GetMapping("/{id}/related")
    public ApiResponse<List<FaqDoc>> related(@PathVariable Long id) {
        return ApiResponse.ok(faqService.relatedOf(TenantContext.requireTenantId(), id));
    }

    @Operation(summary = "设置关联问题", description = "整体替换，先校验目标存在再写入")
    @PutMapping("/{id}/related")
    public ApiResponse<Void> setRelated(@PathVariable Long id, @RequestBody List<Long> relatedIds) {
        faqService.replaceRelated(TenantContext.requireTenantId(), id, relatedIds, operator());
        return ApiResponse.ok(null);
    }

    @Operation(summary = "导入文档生成 FAQ 草稿", description = "支持 txt/md，装配 LLM 时提炼问答对，否则按段落生成草稿")
    @PostMapping(value = "/import-document", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ApiResponse<FaqDocumentService.ImportReport> importDocument(@RequestParam("file") MultipartFile file) {
        try {
            return ApiResponse.ok(documentService.importDocument(
                    TenantContext.requireTenantId(), file.getOriginalFilename(), file.getBytes(), operator()));
        } catch (IOException ex) {
            throw new BizException(ErrorCode.SYSTEM_ERROR, "读取上传文件失败");
        }
    }

    private String operator() {
        TenantInfo info = TenantContext.get();
        return info == null || info.appId() == null ? "admin" : info.appId();
    }

    /** 模板一律按附件直出：浏览器点一下就落成实体文件，curl -OJ 也能直接得到文件。 */
    private ResponseEntity<byte[]> attachment(String filename, String content, MediaType type) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(new MediaType(type, StandardCharsets.UTF_8));
        headers.setContentDisposition(
                ContentDisposition.attachment().filename(filename).build());
        return ResponseEntity.ok().headers(headers).body(content.getBytes(StandardCharsets.UTF_8));
    }

    private FaqCommand toCommand(FaqRequest request) {
        return new FaqCommand(
                request.question(),
                request.answer(),
                parseAnswerType(request.answerType()),
                request.categoryId(),
                request.tags(),
                request.synonyms(),
                request.weight(),
                request.publish(),
                request.effectiveFrom(),
                request.effectiveTo());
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

    private FaqBatchService.TagMode parseTagMode(String value) {
        if (value == null || value.isBlank()) {
            return FaqBatchService.TagMode.ADD;
        }
        FaqBatchService.TagMode mode = EnumParams.parse(FaqBatchService.TagMode.class, value, "mode");
        if (mode == null) {
            throw new BizException(ErrorCode.PARAM_INVALID, "mode 不能为空");
        }
        return mode;
    }
}
