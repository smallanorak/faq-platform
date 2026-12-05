package com.faqplatform.admin.web;

import com.faqplatform.core.audit.AuditAction;
import com.faqplatform.core.context.TenantContext;
import com.faqplatform.core.event.FaqAuditEvent;
import com.faqplatform.core.model.FaqDoc;
import com.faqplatform.core.web.ApiResponse;
import com.faqplatform.core.web.PageResult;
import com.faqplatform.faq.service.FaqService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.validation.annotation.Validated;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 平台端只读查看指定租户的 FAQ 内容（{@code X-Platform-Token}）。
 *
 * <p>平台运营原本只能看到「数字」（用量）与「动作」（审计），看不到内容。客户说
 * 「你们把我们的答案改错了」时，能查到「租户 1 在 15:22 发布了 faq:44」，却点不开 44。
 * 这里补一条只读通道：按 tenantId 分页读 FAQ 与详情。</p>
 *
 * <p>三条边界，都是刻意的：</p>
 * <ul>
 *   <li><b>只读</b>：没有任何写方法。平台要改内容必须走租户令牌，避免"平台能替客户改内容"这种权限。</li>
 *   <li><b>不是 impersonation</b>：不签临时令牌、不切换身份，只在返回里带 tenantId，
 *       审计能看出是平台看的而不是租户管理员看的。</li>
 *   <li><b>留痕</b>：每次列表/详情都写一条 {@code PLATFORM_VIEW_FAQ} 审计，记录操作人、租户与 id。
 *       这是能看到租户数据的通道，必须可追溯到个人。</li>
 * </ul>
 */
@Tag(name = "平台-租户内容", description = "以只读方式查看指定租户的 FAQ，用于排障与内容审计")
@SecurityRequirement(name = "platform-token")
@RestController
@RequestMapping("/api/v1/platform/tenant")
@Validated
public class PlatformTenantContentController {

    private final FaqService faqService;
    private final ApplicationEventPublisher eventPublisher;

    public PlatformTenantContentController(FaqService faqService, ApplicationEventPublisher eventPublisher) {
        this.faqService = faqService;
        this.eventPublisher = eventPublisher;
    }

    @Operation(summary = "查看指定租户的 FAQ 列表",
            description = "status / keyword 可选；只读，每次调用写一条 PLATFORM_VIEW_FAQ 审计")
    @GetMapping("/{tenantId}/faq")
    public ApiResponse<PageResult<FaqDoc>> page(@PathVariable Long tenantId,
                                                @RequestParam(defaultValue = "1") @Min(1) int page,
                                                @RequestParam(defaultValue = "20") @Min(1) @Max(200) int size,
                                                @RequestParam(required = false) String status,
                                                @RequestParam(required = false) String keyword) {
        PageResult<FaqDoc> result = faqService.page(tenantId, status, keyword, null, null, page, size);
        audit(tenantId, "faq:*", "list,page=" + page + ",size=" + size
                + (status == null || status.isBlank() ? "" : ",status=" + status)
                + (keyword == null || keyword.isBlank() ? "" : ",keyword=" + keyword));
        return ApiResponse.ok(result);
    }

    @Operation(summary = "查看指定租户的单条 FAQ",
            description = "含同义词与最近提交/发布人；只读，写一条 PLATFORM_VIEW_FAQ 审计")
    @GetMapping("/{tenantId}/faq/{id}")
    public ApiResponse<FaqDetail> get(@PathVariable Long tenantId, @PathVariable Long id) {
        FaqDoc doc = faqService.require(tenantId, id);
        audit(tenantId, "faq:" + id, "detail");
        return ApiResponse.ok(FaqDetail.of(
                doc.withSynonyms(faqService.synonymsOf(tenantId, id)),
                faqService.statusActors(tenantId, id)));
    }

    private void audit(Long tenantId, String target, String detail) {
        String operator = TenantContext.get() == null ? null : TenantContext.get().appId();
        eventPublisher.publishEvent(new FaqAuditEvent(tenantId, AuditAction.PLATFORM_VIEW_FAQ.name(),
                target, detail, operator == null ? "platform" : operator));
    }
}
