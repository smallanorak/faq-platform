package com.faqplatform.core.model;

import java.util.List;

/**
 * 大模型生成请求。Prompt 模板由租户配置提供，插件不内置提示词。
 *
 * @param systemPrompt 系统提示词（租户可覆盖）
 * @param tenantId     租户 ID，供插件按租户选择模型或核算额度，可为 null
 * @param question     当前问题
 * @param context      召回候选，作为「参考资料」注入提示词
 * @param history      最近若干轮对话，按时间正序；为空表示单轮
 * @param maxTokens    本次生成的最大 token 数
 */
public record LlmRequest(
        String systemPrompt,
        Long tenantId,
        String question,
        List<FaqHit> context,
        List<LlmTurn> history,
        int maxTokens) {

    public LlmRequest {
        context = context == null ? List.of() : List.copyOf(context);
        history = history == null ? List.of() : List.copyOf(history);
    }

    /** 单轮、无租户上下文的简化构造，保持早期调用方与测试的写法可直接使用。 */
    public LlmRequest(String systemPrompt, String question, List<FaqHit> context) {
        this(systemPrompt, null, question, context, List.of(), 512);
    }
}
