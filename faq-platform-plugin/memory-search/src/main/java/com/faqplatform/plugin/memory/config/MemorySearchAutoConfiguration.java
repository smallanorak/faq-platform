package com.faqplatform.plugin.memory.config;

import com.faqplatform.core.repository.FaqStore;
import com.faqplatform.plugin.memory.MemoryPluginProperties;
import com.faqplatform.plugin.memory.MemorySearchPlugin;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;

/**
 * 内存召回插件装配。Lite 模式默认启用；引入 ES/向量插件后可关闭本开关实现降级切换。
 */
@AutoConfiguration(afterName = "com.faqplatform.faq.config.FaqAutoConfiguration")
@EnableConfigurationProperties(MemoryPluginProperties.class)
@ConditionalOnProperty(prefix = "faq.plugin.memory", name = "enabled", havingValue = "true", matchIfMissing = true)
public class MemorySearchAutoConfiguration {

    @Bean
    @ConditionalOnBean(FaqStore.class)
    @ConditionalOnMissingBean
    public MemorySearchPlugin memorySearchPlugin(FaqStore faqStore, MemoryPluginProperties properties) {
        return new MemorySearchPlugin(faqStore, properties.minScore());
    }
}
