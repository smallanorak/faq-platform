package com.faqplatform.core.pipeline;

import com.faqplatform.core.model.SearchRequest;
import com.faqplatform.core.spi.ChitchatPlugin;
import com.faqplatform.core.spi.EmbeddingPlugin;
import com.faqplatform.core.spi.FaqPlugin;
import com.faqplatform.core.spi.FilterPlugin;
import com.faqplatform.core.spi.LlmPlugin;
import com.faqplatform.core.spi.QueryRewritePlugin;
import com.faqplatform.core.spi.RerankPlugin;
import com.faqplatform.core.spi.SearchPlugin;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/**
 * 插件注册表：把容器里的插件按能力归类，供 Pipeline 与运维接口查询。
 * <p>插件缺失不报错，Pipeline 自动降级。</p>
 */
public class PluginRegistry {

    private final List<FaqPlugin> plugins;
    private final List<SearchPlugin> searchPlugins;
    private final List<RerankPlugin> rerankPlugins;
    private final List<LlmPlugin> llmPlugins;
    private final List<FilterPlugin> filterPlugins;
    private final List<EmbeddingPlugin> embeddingPlugins;
    private final List<ChitchatPlugin> chitchatPlugins;
    private final List<QueryRewritePlugin> rewritePlugins;

    public PluginRegistry(List<FaqPlugin> plugins) {
        this.plugins = List.copyOf(plugins);
        Comparator<FaqPlugin> byOrder = Comparator.comparingInt(FaqPlugin::order);
        this.searchPlugins = sorted(plugins, SearchPlugin.class, byOrder);
        this.rerankPlugins = sorted(plugins, RerankPlugin.class, byOrder);
        this.llmPlugins = sorted(plugins, LlmPlugin.class, byOrder);
        this.filterPlugins = sorted(plugins, FilterPlugin.class, byOrder);
        this.embeddingPlugins = sorted(plugins, EmbeddingPlugin.class, byOrder);
        this.chitchatPlugins = sorted(plugins, ChitchatPlugin.class, byOrder);
        this.rewritePlugins = sorted(plugins, QueryRewritePlugin.class, byOrder);
    }

    private static <T extends FaqPlugin> List<T> sorted(
            List<FaqPlugin> source, Class<T> type, Comparator<FaqPlugin> comparator) {
        return source.stream()
                .filter(type::isInstance)
                .map(type::cast)
                .sorted(comparator)
                .toList();
    }

    public Optional<SearchPlugin> pickSearch(SearchRequest request) {
        return searchPlugins.stream()
                .filter(FaqPlugin::enabled)
                .filter(plugin -> plugin.supports(request))
                .findFirst();
    }

    /**
     * 按 order 排序的全部可用召回插件。Pipeline 依次尝试，前一个为空或失败才落到下一个。
     *
     * <p>与 {@link #pickSearch} 的「择一」不同：同时装了 ES 与内存插件时，ES 故障会自动
     * 落到内存索引，而不是直接把空结果返回给调用方。插件在这里按顺序退让，不是二选一的
     * 配置项。</p>
     */
    public List<SearchPlugin> searchCandidates(SearchRequest request) {
        return searchPlugins.stream()
                .filter(FaqPlugin::enabled)
                .filter(plugin -> plugin.supports(request))
                .toList();
    }

    public Optional<SearchPlugin> searchByName(String name) {
        return searchPlugins.stream()
                .filter(plugin -> plugin.name().equals(name))
                .findFirst();
    }

    public Optional<RerankPlugin> rerank() {
        return rerankPlugins.stream().filter(FaqPlugin::enabled).findFirst();
    }

    public Optional<LlmPlugin> llm() {
        return llmPlugins.stream().filter(FaqPlugin::enabled).findFirst();
    }

    /**
     * 按租户取可用生成插件：平台开关关闭时，仍能识别租户自己配置的模型。
     *
     * <p>与 {@link #llm()} 的区别是判定粒度。能力矩阵仍用 {@link #llm()} 反映平台默认是否
     * 接入生成链路，问答编排用本方法按租户决定。</p>
     */
    public Optional<LlmPlugin> llmFor(Long tenantId) {
        return llmPlugins.stream()
                .filter(plugin -> plugin.availableFor(tenantId))
                .findFirst();
    }

    public List<FilterPlugin> filters() {
        return filterPlugins.stream().filter(FaqPlugin::enabled).toList();
    }

    /**
     * 向量化插件。当前 Pipeline 不消费它——存在只是为了「已装配 / 未装配」可被能力矩阵如实披露，
     * 避免接口躺在仓库里却没人知道它到底接没接上。
     */
    public Optional<EmbeddingPlugin> embedding() {
        return embeddingPlugins.stream().filter(FaqPlugin::enabled).findFirst();
    }

    public Optional<ChitchatPlugin> chitchat() {
        return chitchatPlugins.stream().filter(FaqPlugin::enabled).findFirst();
    }

    public Optional<QueryRewritePlugin> rewrite() {
        return rewritePlugins.stream().filter(FaqPlugin::enabled).findFirst();
    }

    public List<FaqPlugin> all() {
        return plugins;
    }
}
