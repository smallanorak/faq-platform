package com.faqplatform.plugin.llm.openai.config;

import com.faqplatform.plugin.llm.openai.OpenAiLlmPlugin;
import com.faqplatform.plugin.llm.openai.OpenAiLlmProperties;
import com.faqplatform.plugin.llm.openai.OpenAiQueryRewritePlugin;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;

/**
 * 生成插件装配。默认关闭：未配置密钥时不应产生任何外部请求，
 * 打开方式是 {@code faq.plugin.llm.openai.enabled=true} 并同时打开
 * {@code faq.pipeline.steps.generate}。
 */
@AutoConfiguration
@EnableConfigurationProperties(OpenAiLlmProperties.class)
@ConditionalOnProperty(prefix = "faq.plugin.llm.openai", name = "enabled", havingValue = "true")
public class OpenAiLlmAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    public OpenAiLlmPlugin openAiLlmPlugin(
            OpenAiLlmProperties properties,
            ObjectProvider<com.faqplatform.core.spi.TenantLlmConfigStore> tenantLlmConfigStore) {
        return new OpenAiLlmPlugin(properties, tenantLlmConfigStore);
    }

    @Bean
    @ConditionalOnMissingBean
    public OpenAiQueryRewritePlugin openAiQueryRewritePlugin(OpenAiLlmProperties properties) {
        return new OpenAiQueryRewritePlugin(properties);
    }
}
