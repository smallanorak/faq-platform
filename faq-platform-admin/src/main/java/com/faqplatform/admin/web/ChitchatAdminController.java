package com.faqplatform.admin.web;

import com.faqplatform.core.context.TenantContext;
import com.faqplatform.core.context.TenantInfo;
import com.faqplatform.core.web.ApiResponse;
import com.faqplatform.faq.service.ChitchatService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.List;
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

/**
 * 租户闲聊问答维护接口。租户来自管理端令牌绑定的身份，不接受客户端传入租户号。
 */
@Tag(name = "租户-闲聊", description = "闲聊问答增删改查与启停")
@SecurityRequirement(name = "admin-token")
@RestController
@RequestMapping("/api/v1/tenant/chitchat")
@Validated
public class ChitchatAdminController {

    private final ChitchatService chitchatService;

    public ChitchatAdminController(ChitchatService chitchatService) {
        this.chitchatService = chitchatService;
    }

    @Operation(summary = "闲聊列表", description = "按 sortNo、id 排序返回本租户全部未删除闲聊")
    @GetMapping
    public ApiResponse<List<ChitchatService.ChitchatView>> list() {
        return ApiResponse.ok(chitchatService.list(TenantContext.requireTenantId()));
    }

    @Operation(summary = "新增闲聊")
    @PostMapping
    public ApiResponse<Long> create(@Valid @RequestBody ChitchatRequest request) {
        return ApiResponse.ok(
                chitchatService.create(TenantContext.requireTenantId(), request.toCommand(), operator()));
    }

    @Operation(summary = "编辑闲聊")
    @PutMapping("/{id}")
    public ApiResponse<Void> update(@PathVariable Long id, @Valid @RequestBody ChitchatRequest request) {
        chitchatService.update(TenantContext.requireTenantId(), id, request.toCommand(), operator());
        return ApiResponse.ok(null);
    }

    @Operation(summary = "启停闲聊")
    @PostMapping("/{id}/enable")
    public ApiResponse<Void> setEnabled(@PathVariable Long id, @RequestParam boolean enabled) {
        chitchatService.setEnabled(TenantContext.requireTenantId(), id, enabled, operator());
        return ApiResponse.ok(null);
    }

    @Operation(summary = "删除闲聊（软删）")
    @DeleteMapping("/{id}")
    public ApiResponse<Void> delete(@PathVariable Long id) {
        chitchatService.delete(TenantContext.requireTenantId(), id, operator());
        return ApiResponse.ok(null);
    }

    private String operator() {
        TenantInfo info = TenantContext.get();
        return info == null || info.appId() == null ? "admin" : info.appId();
    }

    /** 新增/修改入参。enabled 为空按 true 处理。 */
    public record ChitchatRequest(
            @NotBlank(message = "不能为空") @Size(max = 200, message = "长度不能超过 200") String question,
            @NotBlank(message = "不能为空") @Size(max = 1000, message = "长度不能超过 1000") String answer,
            Integer sortNo,
            Boolean enabled) {

        ChitchatService.ChitchatCommand toCommand() {
            return new ChitchatService.ChitchatCommand(question, answer, sortNo, enabled);
        }
    }
}
