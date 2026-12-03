package com.faqplatform.filter.sensitive;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.util.List;

/**
 * 敏感词过滤配置。租户自定义词库后续落库，当前先用配置项。
 *
 * @param enabled 是否启用
 * @param words   敏感词列表
 */
@ConfigurationProperties(prefix = "faq.filter.sensitive")
public record SensitiveWordProperties(
        @DefaultValue("true") boolean enabled,
        @DefaultValue List<String> words) {
}
