package com.faqplatform.account.web;

import com.faqplatform.core.exception.BizException;
import com.faqplatform.core.exception.ErrorCode;
import com.faqplatform.core.web.ApiResponse;
import com.faqplatform.faq.service.FaqDocumentService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;
import java.util.List;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 门户 FAQ 文档导入：先预览拆解结果，人工确认（可改）后再入库草稿。
 *
 * <p>拆解走纯规则，不调用模型：同一份文档重复预览结果一致，也避免把「文档解析失败」变成一次模型费用。
 * 入库只创建 DRAFT，仍要走既有审核发布链路。</p>
 */
@Tag(name = "门户-文档导入", description = "FAQ 文档拆解预览与确认入库")
@RestController
@RequestMapping("/api/v1/console/faq/doc")
@ConditionalOnProperty(prefix = "faq.console", name = "enabled", havingValue = "true", matchIfMissing = true)
public class ConsoleFaqDocController {

    private static final int MAX_CONTENT = 1_000_000;

    private final FaqDocumentService documentService;

    public ConsoleFaqDocController(FaqDocumentService documentService) {
        this.documentService = documentService;
    }

    @Operation(summary = "拆解预览", description = "按策略切分文档并生成问答对；不落库，前端可编辑")
    @PostMapping("/preview")
    public ApiResponse<FaqDocumentService.Preview> preview(@Valid @RequestBody PreviewRequest request) {
        if (request.content().length() > MAX_CONTENT) {
            throw new BizException(ErrorCode.PARAM_INVALID, "文档内容不能超过 1MB，请拆分后上传");
        }
        return ApiResponse.ok(documentService.preview(
                ConsolePrincipal.tenantId(),
                request.filename(),
                request.content(),
                request.strategy(),
                request.maxChars()));
    }

    @Operation(summary = "确认入库", description = "接收预览结果（含人工修改），全部落 DRAFT")
    @PostMapping("/commit")
    public ApiResponse<FaqDocumentService.ImportReport> commit(
            @Valid @RequestBody CommitRequest request, HttpServletRequest http) {
        return ApiResponse.ok(documentService.commit(
                ConsolePrincipal.tenantId(),
                request.items(),
                ConsolePrincipal.operator(ConsolePrincipal.userId(http))));
    }

    /**
     * @param strategy BY_BLANK / BY_HEADING / BY_LENGTH / QA_DIRECT，默认 BY_BLANK
     * @param maxChars BY_LENGTH 每段字数，200–2000
     */
    public record PreviewRequest(
            @Size(max = 200, message = "文件名不能超过 200 字") String filename,
            @NotBlank(message = "文档内容不能为空") String content,
            String strategy,
            int maxChars) {

        public PreviewRequest {
            if (maxChars <= 0) {
                maxChars = 800;
            }
        }
    }

    public record CommitRequest(@NotEmpty(message = "items 不能为空") List<FaqDocumentService.DraftItem> items) {}
}
