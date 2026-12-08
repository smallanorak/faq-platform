package com.faqplatform.account.web;

import com.faqplatform.core.web.ApiResponse;
import com.faqplatform.tenant.service.TenantModelConfigService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.List;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 门户模型设置：平台默认 / 自有 OpenAI 兼容模型。
 *
 * <p>Key 只在保存与探测时明文提交，任何查询都只回掩码；套餐不允许自有模型时保存直接 403。</p>
 */
@Tag(name = "门户-模型设置", description = "平台模型与自有模型的查询、保存与连通性探测")
@RestController
@RequestMapping("/api/v1/console/model")
@ConditionalOnProperty(prefix = "faq.console", name = "enabled", havingValue = "true", matchIfMissing = true)
public class ConsoleModelController {

    private final TenantModelConfigService modelConfigService;

    public ConsoleModelController(TenantModelConfigService modelConfigService) {
        this.modelConfigService = modelConfigService;
    }

    @Operation(summary = "当前模型配置", description = "未配置自有模型时返回 PLATFORM")
    @GetMapping
    public ApiResponse<TenantModelConfigService.ModelView> current() {
        return ApiResponse.ok(modelConfigService.current(ConsolePrincipal.tenantId()));
    }

    @Operation(summary = "保存模型配置", description = "source=PLATFORM 清除自有配置；CUSTOM 需套餐支持并填 baseUrl/model")
    @PutMapping
    public ApiResponse<TenantModelConfigService.ModelView> save(
            @Valid @RequestBody SaveRequest request, HttpServletRequest http) {
        long userId = ConsolePrincipal.userId(http);
        return ApiResponse.ok(modelConfigService.save(
                ConsolePrincipal.tenantId(),
                new TenantModelConfigService.SaveCommand(
                        request.source(), request.provider(), request.baseUrl(), request.model(), request.apiKey()),
                userId));
    }

    @Operation(summary = "测试连接", description = "发一条 8 token 的探测请求，超时 8 秒；失败只记录状态不阻断保存")
    @PostMapping("/test")
    public ApiResponse<TenantModelConfigService.ProbeResult> test(@Valid @RequestBody SaveRequest request) {
        return ApiResponse.ok(modelConfigService.probe(
                ConsolePrincipal.tenantId(),
                new TenantModelConfigService.SaveCommand(
                        request.source(), request.provider(), request.baseUrl(), request.model(), request.apiKey())));
    }

    @Operation(summary = "最近测试记录", description = "平台默认与自有模型最近 10 次探测结果，用于定位网络、Key、模型名问题")
    @GetMapping("/probes")
    public ApiResponse<List<TenantModelConfigService.ProbeLogView>> probes(
            @RequestParam(defaultValue = "10") int limit) {
        return ApiResponse.ok(modelConfigService.recentProbes(ConsolePrincipal.tenantId(), limit));
    }

    /**
     * @param source  PLATFORM / CUSTOM
     * @param baseUrl OpenAI 兼容版本段，如 https://api.deepseek.com/v1
     * @param model   模型名
     * @param apiKey  明文 Key；保存时留空表示沿用已存 Key
     */
    public record SaveRequest(
            @NotBlank(message = "source 不能为空") String source,
            String provider,
            @Size(max = 255, message = "baseUrl 不能超过 255 字") String baseUrl,
            @Size(max = 64, message = "模型名不能超过 64 字") String model,
            @Size(max = 200, message = "API Key 不能超过 200 字") String apiKey) {}
}
