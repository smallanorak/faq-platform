package com.faqplatform.filter.config;

import com.faqplatform.filter.sensitive.SensitiveWordFilterPlugin;
import com.faqplatform.filter.sensitive.SensitiveWordProperties;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;

/**
 * 过滤器模块自动装配。关闭开关后不注册任何过滤插件，Pipeline 自动跳过过滤步骤。
 */
@AutoConfiguration
@EnableConfigurationProperties(SensitiveWordProperties.class)
@ConditionalOnProperty(prefix = "faq.filter.sensitive", name = "enabled", havingValue = "true", matchIfMissing = true)
public class FilterAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    public SensitiveWordFilterPlugin sensitiveWordFilterPlugin(SensitiveWordProperties properties) {
        return new SensitiveWordFilterPlugin(properties.words(), properties.wordsFile());
    }
}
