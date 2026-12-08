package com.faqplatform.plugin.llm.openai.config;

import com.faqplatform.plugin.llm.openai.OpenAiLlmPlugin;
import com.faqplatform.plugin.llm.openai.OpenAiLlmProperties;
import com.faqplatform.plugin.llm.openai.OpenAiQueryRewritePlugin;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;

/**
 * 生成插件装配。插件始终装配，平台默认是否启用由 {@code faq.plugin.llm.openai.enabled}
 * 控制；租户自有模型不受平台开关影响，只要配置可用就按租户生效。
 *
 * <p>平台默认生成还需要同时打开 {@code faq.pipeline.steps.generate}。</p>
 */
@AutoConfiguration
@EnableConfigurationProperties(OpenAiLlmProperties.class)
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
