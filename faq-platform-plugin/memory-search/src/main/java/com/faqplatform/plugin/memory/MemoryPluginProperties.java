package com.faqplatform.plugin.memory;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * 内存召回插件配置。
 *
 * @param minScore 召回分数下限，低于该值的候选直接丢弃，避免把无关问题透给调用方
 */
@ConfigurationProperties(prefix = "faq.plugin.memory")
public record MemoryPluginProperties(
        @DefaultValue("0.2") double minScore) {
}
