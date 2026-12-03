package com.faqplatform.core.model;

/**
 * 大模型生成请求。Prompt 模板由租户配置提供，插件不内置提示词。
 */
public record LlmRequest(
        String systemPrompt,
        String question,
        java.util.List<FaqHit> context) {
}
