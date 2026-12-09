package com.faqplatform.openapi.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * OpenAI 兼容层配置。
 *
 * <p>默认关闭：关闭时不注册 {@code /v1/**} 控制器，路径直接 404，主链路不受影响。</p>
 *
 * @param enabled         是否启用
 * @param defaultModel    回显给客户端的模型名（真实模型由租户/平台配置决定）
 * @param maxTokens       单次请求 token 上限，覆盖请求里的 {@code max_tokens}
 * @param maxMessages     允许的最大消息条数，超出返回 400
 * @param allowTools      是否允许请求带 {@code tools}；一期不支持工具执行，默认 false 直接拒绝
 */
@ConfigurationProperties(prefix = "faq.openai-compat")
public record OpenAiCompatProperties(
        @DefaultValue("false") boolean enabled,
        @DefaultValue("faq-platform") String defaultModel,
        @DefaultValue("1024") int maxTokens,
        @DefaultValue("40") int maxMessages,
        @DefaultValue("false") boolean allowTools) {}
