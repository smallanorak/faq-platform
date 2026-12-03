package com.faqplatform.core.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * 平台级配置。
 *
 * @param mode 运行模式：LITE / STANDARD / RAG
 */
@ConfigurationProperties(prefix = "faq")
public record FaqProperties(
        @DefaultValue("LITE") FaqMode mode) {
}
