package com.faqplatform.plugin.vector.config;

import com.faqplatform.core.repository.FaqStore;
import com.faqplatform.plugin.vector.VectorEmbeddingClient;
import com.faqplatform.plugin.vector.VectorSearchPlugin;
import com.faqplatform.plugin.vector.VectorSearchProperties;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;

/**
 * 语义召回插件装配。
 *
 * <p>默认关闭（{@code faq.plugin.vector.enabled=true} 才装配）：多引一个模块不该让没有
 * embedding 服务的部署起不来。开启后 order=1 优先于 ES（5）与内存插件（10），
 * embedding 服务不可用时由 Pipeline 自动退回下一个插件。</p>
 */
@AutoConfiguration(afterName = "com.faqplatform.faq.config.FaqAutoConfiguration")
@EnableConfigurationProperties(VectorSearchProperties.class)
@ConditionalOnProperty(prefix = "faq.plugin.vector", name = "enabled", havingValue = "true")
public class VectorSearchAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    public VectorEmbeddingClient vectorEmbeddingClient(VectorSearchProperties properties) {
        return new VectorEmbeddingClient(
                properties.baseUrl(), properties.apiKey(), properties.model(), properties.timeoutMs());
    }

    @Bean
    @ConditionalOnBean(FaqStore.class)
    @ConditionalOnMissingBean
    public VectorSearchPlugin vectorSearchPlugin(
            VectorEmbeddingClient client, FaqStore faqStore, VectorSearchProperties properties) {
        return new VectorSearchPlugin(client, faqStore, properties.minScore(), properties.batchSize());
    }
}
