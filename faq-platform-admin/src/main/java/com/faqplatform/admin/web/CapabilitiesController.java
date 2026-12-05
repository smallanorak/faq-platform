package com.faqplatform.admin.web;

import com.faqplatform.core.pipeline.PipelineProperties;
import com.faqplatform.core.pipeline.PluginRegistry;
import com.faqplatform.core.spi.LlmPlugin;
import com.faqplatform.core.spi.SearchPlugin;
import com.faqplatform.core.web.ApiResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.Properties;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 能力矩阵：调用方在接入前先问一句「这个实例现在能做什么」，避免按文档猜。
 * <p>结论由「插件是否装配」与「步骤开关」共同推导：任一侧关闭，对应能力就是 false。</p>
 */
@Tag(name = "租户-能力", description = "实例能力矩阵")
@SecurityRequirement(name = "admin-token")
@RestController
@RequestMapping("/api/v1/tenant")
public class CapabilitiesController {

    private final PluginRegistry pluginRegistry;
    private final PipelineProperties pipelineProperties;
    private final String buildVersion;

    public CapabilitiesController(
            PluginRegistry pluginRegistry,
            PipelineProperties pipelineProperties,
            @Value("${faq.build-version:}") String buildVersion) {
        this.pluginRegistry = pluginRegistry;
        this.pipelineProperties = pipelineProperties;
        this.buildVersion = resolveVersion(buildVersion);
    }

    @Operation(summary = "实例能力矩阵")
    @GetMapping("/capabilities")
    public ApiResponse<Capabilities> capabilities() {
        PipelineProperties.Steps steps = pipelineProperties.steps();
        List<String> plugins = pluginRegistry.all().stream()
                .map(plugin -> plugin.name() + (plugin.enabled() ? "" : "(disabled)"))
                .toList();
        boolean recall =
                pluginRegistry.all().stream().anyMatch(plugin -> plugin instanceof SearchPlugin && plugin.enabled());
        boolean generate = steps.generate() && pluginRegistry.llm().isPresent();
        boolean streaming =
                generate && pluginRegistry.llm().map(LlmPlugin::streaming).orElse(false);
        return ApiResponse.ok(new Capabilities(
                recall,
                steps.filter() && !pluginRegistry.filters().isEmpty(),
                steps.rerank() && pluginRegistry.rerank().isPresent(),
                generate,
                streaming,
                pluginRegistry.embedding().isPresent(),
                true,
                plugins,
                steps,
                buildVersion));
    }

    /**
     * 版本来源优先级：显式配置（容器打标签 / 灰度标识） &gt; 构建期 build-info &gt; dev。
     *
     * <p>{@code META-INF/build-info.properties} 由 spring-boot-maven-plugin 的 build-info 目标生成，
     * 只在 package 之后存在；IDE 里直接跑 main 时仍是 dev，这是预期行为。带时间戳是为了区分
     * "同一版本号但重新构建过"的两个包——私有化现场最常见的争议就是「你换过包没有」。
     */
    private static String resolveVersion(String configured) {
        if (configured != null && !configured.isBlank()) {
            return configured.trim();
        }
        try (InputStream in = CapabilitiesController.class.getResourceAsStream("/META-INF/build-info.properties")) {
            if (in == null) {
                return "dev";
            }
            Properties props = new Properties();
            props.load(in);
            String version = props.getProperty("build.version", "dev");
            String time = props.getProperty("build.time", "");
            // build.time 是 ISO-8601（2026-12-04T08:12:33.123Z），截到分钟便于人工比对
            return time.length() >= 16 ? version + "@" + time.substring(0, 16) : version;
        } catch (IOException ex) {
            return "dev";
        }
    }

    /**
     * @param recall     是否有可用的召回插件
     * @param filters    是否启用内容过滤且已装配过滤器
     * @param rerank     是否启用重排且已装配重排插件
     * @param generate   是否允许大模型生成且已装配 LLM 插件
     * @param streaming  是否支持流式问答：生成已开启，且插件声明支持增量输出
     * @param embedding  是否装配了向量化插件；当前仓库无实现，恒为 false，接入后自动变 true
     * @param statistics 是否提供统计与审计（server 装配固定为 true）
     * @param plugins    已装配插件清单，后缀 (disabled) 表示当前被关闭
     * @param steps      Pipeline 步骤开关原样透出
     * @param buildVersion 构建版本，未注入时为 dev
     */
    public record Capabilities(
            boolean recall,
            boolean filters,
            boolean rerank,
            boolean generate,
            boolean streaming,
            boolean embedding,
            boolean statistics,
            List<String> plugins,
            PipelineProperties.Steps steps,
            String buildVersion) {}
}
