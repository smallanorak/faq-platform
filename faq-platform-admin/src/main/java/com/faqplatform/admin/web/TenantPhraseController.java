package com.faqplatform.admin.web;

import com.faqplatform.core.context.TenantContext;
import com.faqplatform.core.context.TenantInfo;
import com.faqplatform.core.web.ApiResponse;
import com.faqplatform.faq.service.TenantPhraseService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.nio.charset.StandardCharsets;
import java.util.List;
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

/**
 * 租户管理员场景话术接口：四个引擎场景（开场白、兜底、转人工、结束语）加九个客服快捷话术场景。
 * <p>租户来自管理端令牌绑定的身份，不接受客户端传入的租户号。
 * 同一场景最多一条启用记录，重复启用返回 400。</p>
 */
@Tag(name = "租户-常用语", description = "场景话术维护，兜底话术供问答 Pipeline 直接使用")
@SecurityRequirement(name = "admin-token")
@RestController
@RequestMapping("/api/v1/tenant/phrase")
public class TenantPhraseController {

    private final TenantPhraseService phraseService;

    public TenantPhraseController(TenantPhraseService phraseService) {
        this.phraseService = phraseService;
    }

    @Operation(summary = "话术列表", description = "按场景、排序号返回；只含本租户未删除记录")
    @GetMapping
    public ApiResponse<List<TenantPhraseService.PhraseView>> list() {
        return ApiResponse.ok(phraseService.list(TenantContext.requireTenantId()));
    }

    @Operation(
            summary = "新增话术",
            description =
                    "scene 取 GREETING/FALLBACK/TRANSFER_HUMAN/CLOSING/SERVICE_HOURS/ORDER_STATUS/SHIPPING/REFUND/INVOICE/ACCOUNT/PRICE/COMPLAINT/BUSY；同场景已有启用记录时返回 400")
    @PostMapping
    public ApiResponse<Long> create(@Valid @RequestBody PhraseRequest request) {
        return ApiResponse.ok(phraseService.create(TenantContext.requireTenantId(), command(request), operator()));
    }

    @Operation(summary = "通用话术模板", description = "每个场景一条通用文案（共 13 条），不落库；给「一键套用」做预览用")
    @GetMapping("/templates")
    public ApiResponse<List<TenantPhraseService.PhraseTemplate>> templates() {
        return ApiResponse.ok(TenantPhraseService.defaultTemplates());
    }

    @Operation(summary = "一键套用通用模板", description = "只补本租户还没有记录的场景，已有记录（含停用）一律跳过，重复调用幂等")
    @PostMapping("/templates/apply")
    public ApiResponse<TenantPhraseService.ApplyResult> applyTemplates() {
        return ApiResponse.ok(phraseService.applyTemplates(TenantContext.requireTenantId(), operator()));
    }

    @Operation(summary = "编辑话术")
    @PutMapping("/{id}")
    public ApiResponse<Void> update(@PathVariable Long id, @Valid @RequestBody PhraseRequest request) {
        phraseService.update(TenantContext.requireTenantId(), id, command(request), operator());
        return ApiResponse.ok(null);
    }

    @Operation(summary = "下载导入模板", description = "直接下载 .csv；只含表头与 # 注释，原样上传得 0 条")
    @GetMapping("/import-template")
    public ResponseEntity<byte[]> importTemplate() {
        String content = TenantPhraseService.importTemplate();
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(new MediaType("text", "csv", StandardCharsets.UTF_8));
        headers.setContentDisposition(ContentDisposition.attachment()
                .filename("phrase-import-template.csv")
                .build());
        return ResponseEntity.ok().headers(headers).body(content.getBytes(StandardCharsets.UTF_8));
    }

    @Operation(summary = "导入 CSV", description = "按「场景+标题」判重；dryRun=true 只校验不落库；同场景启用冲突的行按停用导入并在 warnings 里说明")
    @PostMapping(value = "/import", consumes = MediaType.TEXT_PLAIN_VALUE)
    public ApiResponse<TenantPhraseService.PhraseImportReport> importCsv(
            @RequestBody String csv, @RequestParam(defaultValue = "true") boolean dryRun) {
        return ApiResponse.ok(phraseService.importCsv(TenantContext.requireTenantId(), csv, dryRun, operator()));
    }

    @Operation(summary = "启用 / 停用话术", description = "启用时若同场景已有其它启用记录返回 400")
    @PutMapping("/{id}/enabled")
    public ApiResponse<Void> setEnabled(@PathVariable Long id, @RequestParam boolean enabled) {
        phraseService.setEnabled(TenantContext.requireTenantId(), id, enabled, operator());
        return ApiResponse.ok(null);
    }

    @Operation(summary = "删除话术（软删）")
    @DeleteMapping("/{id}")
    public ApiResponse<Void> delete(@PathVariable Long id) {
        phraseService.delete(TenantContext.requireTenantId(), id, operator());
        return ApiResponse.ok(null);
    }

    private TenantPhraseService.PhraseCommand command(PhraseRequest request) {
        return new TenantPhraseService.PhraseCommand(
                request.scene(),
                request.title(),
                request.content(),
                request.sortNo(),
                request.enabled(),
                request.remark());
    }

    /** 操作人取自令牌名（AdminAuthFilter 写入 appId），缺省回落 admin。 */
    private String operator() {
        TenantInfo info = TenantContext.get();
        return info == null || info.appId() == null ? "admin" : info.appId();
    }
}
