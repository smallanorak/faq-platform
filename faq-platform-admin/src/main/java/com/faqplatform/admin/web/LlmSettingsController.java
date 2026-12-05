package com.faqplatform.admin.web;

import com.faqplatform.core.context.TenantContext;
import com.faqplatform.core.exception.BizException;
import com.faqplatform.core.exception.ErrorCode;
import com.faqplatform.core.spi.SystemPromptStore;
import com.faqplatform.core.web.ApiResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Size;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 租户级系统提示词：读写当前租户的生成口径。
 *
 * <p>与插件配置的分工：插件里的 {@code system-prompt} 是全局默认值，这里配的是租户覆盖。
 * 招回的候选仍由插件拼在提示词之后，这里只决定「怎么说话、说给谁听」。</p>
 *
 * <p>未接入数据源的 Lite 形态没有存储实现，GET 返回 available=false，PUT 返回 503。</p>
 */
@Tag(name = "租户-生成设置", description = "租户级系统提示词")
@SecurityRequirement(name = "admin-token")
@RestController
@RequestMapping("/api/v1/tenant/llm-settings")
public class LlmSettingsController {

    /** 与 tenant.llm_system_prompt 列宽一致。 */
    static final int MAX_PROMPT_LENGTH = 1000;

    private final ObjectProvider<SystemPromptStore> storeProvider;

    public LlmSettingsController(ObjectProvider<SystemPromptStore> storeProvider) {
        this.storeProvider = storeProvider;
    }

    @Operation(summary = "查询当前租户的系统提示词",
            description = "systemPrompt 为 null 表示未配置，生成时使用插件默认提示词")
    @GetMapping
    public ApiResponse<LlmSettings> get() {
        SystemPromptStore store = storeProvider.getIfAvailable();
        String prompt = store == null ? null : store.promptFor(TenantContext.requireTenantId());
        return ApiResponse.ok(new LlmSettings(prompt, MAX_PROMPT_LENGTH, store != null));
    }

    @Operation(summary = "设置当前租户的系统提示词",
            description = "传空串或 null 表示清除，回落插件默认值；本机立即生效，多实例最迟一个缓存周期")
    @PutMapping
    public ApiResponse<LlmSettings> update(@Valid @RequestBody UpdateRequest request) {
        SystemPromptStore store = storeProvider.getIfAvailable();
        if (store == null) {
            throw new BizException(ErrorCode.PLUGIN_UNAVAILABLE, "当前部署没有租户配置存储");
        }
        Long tenantId = TenantContext.requireTenantId();
        store.save(tenantId, request.systemPrompt());
        return ApiResponse.ok(new LlmSettings(store.promptFor(tenantId), MAX_PROMPT_LENGTH, true));
    }

    /**
     * @param systemPrompt 当前提示词；null 表示未配置
     * @param maxLength    允许的最大长度
     * @param available    当前部署是否具备存储（Lite 形态为 false）
     */
    public record LlmSettings(String systemPrompt, int maxLength, boolean available) {
    }

    /**
     * @param systemPrompt 新的提示词，空白表示清除
     */
    public record UpdateRequest(@Size(max = MAX_PROMPT_LENGTH, message = "系统提示词不能超过 1000 字")
                                String systemPrompt) {
    }
}
