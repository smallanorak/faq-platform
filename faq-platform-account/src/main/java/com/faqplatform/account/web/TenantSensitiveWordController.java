package com.faqplatform.account.web;

import com.faqplatform.core.context.TenantContext;
import com.faqplatform.core.context.TenantInfo;
import com.faqplatform.core.web.ApiResponse;
import com.faqplatform.filter.sensitive.SensitiveWordAdminService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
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
 * 管理台敏感词：平台内置词库只读，本租户词条可维护。
 *
 * <p>平台内置词（tenant_id = 0）由迁移脚本维护，任何租户都改不了，这里只提供查看；
 * 本租户词条支持新增、改类别/动作/启停与删除，动作含 ALLOW（白名单），
 * 用来豁免平台词库里误伤业务正常表达的词。</p>
 *
 * <p>门户 {@code ConsoleSensitiveWordController} 仍在，两套入口共用
 * {@link SensitiveWordAdminService}，写操作都会清词库缓存并写审计。</p>
 */
@Tag(name = "管理台-敏感词", description = "平台内置词库只读，本租户词条可维护")
@SecurityRequirement(name = "admin-token")
@RestController
@RequestMapping("/api/v1/tenant/sensitive-words")
public class TenantSensitiveWordController {

    private final SensitiveWordAdminService service;

    public TenantSensitiveWordController(SensitiveWordAdminService service) {
        this.service = service;
    }

    @Operation(summary = "词条分页", description = "scope=builtin 看平台内置词（只读），scope=mine 看本租户自建词；默认 builtin")
    @GetMapping
    public ApiResponse<SensitiveWordAdminService.Page> list(
            @RequestParam(defaultValue = "builtin") String scope,
            @RequestParam(required = false) String category,
            @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        long tenantId = TenantContext.requireTenantId();
        if ("mine".equalsIgnoreCase(scope)) {
            return ApiResponse.ok(service.list(tenantId, category, keyword, page, size));
        }
        return ApiResponse.ok(service.listPlatform(category, keyword, page, size));
    }

    @Operation(summary = "词库概况", description = "平台内置总量与类别分布、本租户自建量、当前生效量")
    @GetMapping("/summary")
    public ApiResponse<SensitiveWordAdminService.SummaryView> summary() {
        return ApiResponse.ok(service.summary(TenantContext.requireTenantId()));
    }

    @Operation(summary = "新增词条", description = "动作可选 BLOCK/MASK/WARN/ALLOW；ALLOW 为白名单，用于豁免平台词；同租户重复词返回 400")
    @PostMapping
    public ApiResponse<SensitiveWordAdminService.WordView> create(@Valid @RequestBody CreateRequest request) {
        return ApiResponse.ok(service.create(
                TenantContext.requireTenantId(),
                request.word(),
                request.category(),
                request.action(),
                null,
                operator()));
    }

    @Operation(summary = "修改词条", description = "只能改本租户的词；传 null 表示不变")
    @PutMapping("/{id}")
    public ApiResponse<SensitiveWordAdminService.WordView> update(
            @PathVariable long id, @Valid @RequestBody UpdateRequest request) {
        return ApiResponse.ok(service.update(
                TenantContext.requireTenantId(),
                id,
                request.category(),
                request.action(),
                request.enabled(),
                null,
                operator()));
    }

    @Operation(summary = "删除词条", description = "软删；平台内置词不受影响")
    @DeleteMapping("/{id}")
    public ApiResponse<Void> delete(@PathVariable long id) {
        service.delete(TenantContext.requireTenantId(), id, null, operator());
        return ApiResponse.ok(null);
    }

    /** 管理端令牌上的显示名，写审计用。 */
    private static String operator() {
        TenantInfo info = TenantContext.get();
        if (info == null || info.appId() == null || info.appId().isBlank()) {
            return "admin";
        }
        return "admin:" + info.appId();
    }

    /**
     * @param word     词条，后端归一化为小写去空白
     * @param category ILLEGAL/POLITICAL/PORN/VIOLENCE/ABUSE/INSULT/AD/PRIVACY
     * @param action   BLOCK/MASK/WARN/ALLOW
     */
    public record CreateRequest(
            @NotBlank(message = "词条不能为空") @Size(max = 64, message = "词条不能超过 64 字") String word,
            @NotBlank(message = "类别不能为空") String category,
            @NotBlank(message = "动作不能为空") String action) {}

    public record UpdateRequest(String category, String action, Boolean enabled) {}
}
