package com.faqplatform.account.web;

import com.faqplatform.core.web.ApiResponse;
import com.faqplatform.filter.sensitive.SensitiveWordAdminService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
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
 * 门户敏感词：租户词条 CRUD、导入（可先预览）、平台模板说明。
 *
 * <p>平台模板词只读，这里只维护本租户的词；导入文本按行解析，
 * 具体词条不写日志、不回显到审计，避免敏感内容二次落库。</p>
 */
@Tag(name = "门户-敏感词", description = "租户词条管理、批量导入与平台模板统计")
@RestController
@RequestMapping("/api/v1/console/sensitive-words")
@ConditionalOnProperty(prefix = "faq.console", name = "enabled", havingValue = "true", matchIfMissing = true)
public class ConsoleSensitiveWordController {

    private final SensitiveWordAdminService service;

    public ConsoleSensitiveWordController(SensitiveWordAdminService service) {
        this.service = service;
    }

    @Operation(
            summary = "词条分页",
            description = "scope=mine（默认）只回本租户的词；scope=builtin 看平台内置词，只读；类别可选，关键词模糊匹配")
    @GetMapping
    public ApiResponse<SensitiveWordAdminService.Page> list(
            @RequestParam(defaultValue = "mine") String scope,
            @RequestParam(required = false) String category,
            @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        long tenantId = ConsolePrincipal.tenantId();
        if ("builtin".equalsIgnoreCase(scope)) {
            return ApiResponse.ok(service.listPlatform(category, keyword, page, size));
        }
        return ApiResponse.ok(service.list(tenantId, category, keyword, page, size));
    }

    @Operation(summary = "新增词条", description = "同租户重复词直接拒绝；上限 5000 条")
    @PostMapping
    public ApiResponse<SensitiveWordAdminService.WordView> create(
            @Valid @RequestBody CreateRequest request, HttpServletRequest http) {
        long userId = ConsolePrincipal.userId(http);
        return ApiResponse.ok(service.create(
                ConsolePrincipal.tenantId(), request.word(), request.category(), request.action(), userId));
    }

    @Operation(summary = "修改词条", description = "可改类别、动作、启停；传 null 表示不变")
    @PutMapping("/{id}")
    public ApiResponse<SensitiveWordAdminService.WordView> update(
            @PathVariable long id, @Valid @RequestBody UpdateRequest request, HttpServletRequest http) {
        long userId = ConsolePrincipal.userId(http);
        return ApiResponse.ok(service.update(
                ConsolePrincipal.tenantId(), id, request.category(), request.action(), request.enabled(), userId));
    }

    @Operation(summary = "删除词条", description = "软删，导入记录与审计仍可追溯")
    @DeleteMapping("/{id}")
    public ApiResponse<Void> delete(@PathVariable long id, HttpServletRequest http) {
        service.delete(ConsolePrincipal.tenantId(), id, ConsolePrincipal.userId(http));
        return ApiResponse.ok(null);
    }

    @Operation(summary = "导入词条", description = "preview=true 只解析不落库；txt 每行一词，csv 为 word,category,action")
    @PostMapping("/import")
    public ApiResponse<SensitiveWordAdminService.ImportResult> importWords(
            @Valid @RequestBody ImportRequest request, HttpServletRequest http) {
        long userId = ConsolePrincipal.userId(http);
        return ApiResponse.ok(service.importWords(
                ConsolePrincipal.tenantId(),
                request.filename(),
                Arrays.asList(request.content().split("\\r?\\n")),
                userId,
                Boolean.TRUE.equals(request.preview())));
    }

    @Operation(
            summary = "导入模板",
            description = "format=csv 为三列模板（word,category,action），format=txt 为每行一词；均只含 # 注释，原样上传得 0 条")
    @GetMapping("/import-template")
    public ResponseEntity<byte[]> importTemplate(@RequestParam(defaultValue = "csv") String format) {
        boolean txt = "txt".equalsIgnoreCase(format);
        String content = txt ? service.importTemplateTxt() : service.importTemplateCsv();
        String filename = txt ? "sensitive-words-template.txt" : "sensitive-words-template.csv";
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(
                txt
                        ? new MediaType("text", "plain", StandardCharsets.UTF_8)
                        : new MediaType("text", "csv", StandardCharsets.UTF_8));
        headers.setContentDisposition(
                ContentDisposition.attachment().filename(filename).build());
        return ResponseEntity.ok().headers(headers).body(content.getBytes(StandardCharsets.UTF_8));
    }

    @Operation(summary = "平台模板统计", description = "只披露类别与条数，不返回具体词条")
    @GetMapping("/template")
    public ApiResponse<SensitiveWordAdminService.TemplateView> template() {
        return ApiResponse.ok(service.template());
    }

    @Operation(summary = "试跑检测", description = "按当前生效词库匹配一段文本，命中词只露首字")
    @PostMapping("/check")
    public ApiResponse<SensitiveWordAdminService.CheckResult> check(@Valid @RequestBody CheckRequest request) {
        return ApiResponse.ok(service.check(ConsolePrincipal.tenantId(), request.text()));
    }

    /**
     * @param word     词条，后端归一化为小写去空白
     * @param category 类别；缺省 ILLEGAL
     * @param action   BLOCK / MASK；缺省 BLOCK
     */
    public record CreateRequest(
            @NotBlank(message = "词条不能为空") @Size(max = 64, message = "词条不能超过 64 字") String word,
            String category,
            String action) {}

    public record UpdateRequest(String category, String action, Boolean enabled) {}

    /**
     * @param content 文件全文；每行一词或 word,category,action
     * @param preview true 只预览不写库
     */
    public record ImportRequest(
            @Size(max = 255, message = "文件名不能超过 255 字") String filename,
            @NotBlank(message = "导入内容不能为空") @Size(max = 500_000, message = "单次导入内容过大") String content,
            Boolean preview) {}

    /** @param text 待检测文本，最长 5000 字 */
    public record CheckRequest(
            @NotBlank(message = "待检测文本不能为空") @Size(max = 5000, message = "单次检测文本不能超过 5000 字") String text) {}
}
