package com.faqplatform.core.model;

/**
 * 一次生成的 token 用量。字段为 null 表示服务端没有返回用量，不表示 0。
 *
 * @param promptTokens     提示词 token 数
 * @param completionTokens 生成 token 数
 */
public record LlmUsage(Integer promptTokens, Integer completionTokens) {

    /** 是否至少有一项可用。 */
    public boolean present() {
        return promptTokens != null || completionTokens != null;
    }

    /** 总量只在两项都已知时给出，避免把缺失项当 0 算出偏小的数。 */
    public Integer total() {
        return promptTokens == null || completionTokens == null ? null : promptTokens + completionTokens;
    }
}
