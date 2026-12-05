package com.faqplatform.plugin.rerank.openai.config;

import com.faqplatform.plugin.rerank.openai.OpenAiRerankPlugin;
import com.faqplatform.plugin.rerank.openai.OpenAiRerankProperties;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;

/**
 * 重排插件装配。默认关闭：未配置 embedding 服务时不应产生任何外部请求，
 * 打开方式是 {@code faq.plugin.rerank.openai.enabled=true} 并同时打开
 * {@code faq.pipeline.steps.rerank}。
 */
@AutoConfiguration
@EnableConfigurationProperties(OpenAiRerankProperties.class)
@ConditionalOnProperty(prefix = "faq.plugin.rerank.openai", name = "enabled", havingValue = "true")
public class OpenAiRerankAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    public OpenAiRerankPlugin openAiRerankPlugin(OpenAiRerankProperties properties) {
        return new OpenAiRerankPlugin(properties);
    }
}
