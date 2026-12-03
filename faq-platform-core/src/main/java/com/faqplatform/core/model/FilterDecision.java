package com.faqplatform.core.model;

/**
 * 内容过滤裁决结果。
 *
 * @param allowed 是否放行
 * @param text    过滤后的文本（命中敏感词时可能是脱敏后的内容）
 * @param reason  拒绝原因，便于审计
 */
public record FilterDecision(boolean allowed, String text, String reason) {

    public static FilterDecision pass(String text) {
        return new FilterDecision(true, text, null);
    }

    public static FilterDecision block(String reason) {
        return new FilterDecision(false, null, reason);
    }
}
