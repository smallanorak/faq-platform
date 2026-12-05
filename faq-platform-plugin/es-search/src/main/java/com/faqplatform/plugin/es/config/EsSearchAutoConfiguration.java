package com.faqplatform.plugin.es.config;

import com.faqplatform.core.repository.FaqStore;
import com.faqplatform.plugin.es.EsClient;
import com.faqplatform.plugin.es.EsPluginProperties;
import com.faqplatform.plugin.es.EsSearchPlugin;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;

/**
 * Elasticsearch 召回插件装配。
 *
 * <p>默认关闭（{@code faq.plugin.es.enabled=true} 才装配）：多引一个模块不该让没有 ES 的
 * 部署起不来。开启后 order=5 优先于内存插件的 10，ES 不可用时由 Pipeline 自动退回内存索引。</p>
 */
@AutoConfiguration(afterName = "com.faqplatform.faq.config.FaqAutoConfiguration")
@EnableConfigurationProperties(EsPluginProperties.class)
@ConditionalOnProperty(prefix = "faq.plugin.es", name = "enabled", havingValue = "true")
public class EsSearchAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    public EsClient esClient(EsPluginProperties properties) {
        return new EsClient(
                properties.uri(),
                properties.indexPrefix(),
                properties.username(),
                properties.password(),
                properties.timeoutMs());
    }

    @Bean
    @ConditionalOnBean(FaqStore.class)
    @ConditionalOnMissingBean
    public EsSearchPlugin esSearchPlugin(EsClient client, FaqStore faqStore, EsPluginProperties properties) {
        return new EsSearchPlugin(client, faqStore, properties.minScore(), properties.bootstrapBatch());
    }
}
