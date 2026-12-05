package com.faqplatform.core.model;

/**
 * 一次生成的完整结果：文本与用量。
 *
 * @param text  生成文本；插件返回空串表示没有产出，由 Pipeline 降级为兜底答案
 * @param usage token 用量；服务端未返回时为 null
 */
public record LlmCompletion(String text, LlmUsage usage) {
}
