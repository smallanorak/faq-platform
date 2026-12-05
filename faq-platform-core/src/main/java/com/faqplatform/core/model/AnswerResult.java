package com.faqplatform.core.model;

import java.util.List;

/**
 * 问答最终结果。
 *
 * @param source     答案来源：直接命中 FAQ / 大模型生成 / 兜底 / 被安全策略拒绝
 * @param answer     返回给调用方的答案文本
 * @param hits       召回的候选列表（按分数倒序），便于调用方做二次处理
 * @param traceId    链路 ID，反馈接口凭此回传
 * @param costMs     本次处理耗时
 * @param suggestion 兜底时的建议问题：取召回最高分的那条标准问题原文，供前端渲染成
 *                   「你是不是想问…」；非兜底或无可建议项时为 null
 * @param usage      生成类答案的 token 用量；未走生成或服务端未返回时为 null
 */
public record AnswerResult(
        Source source,
        String answer,
        List<FaqHit> hits,
        String traceId,
        long costMs,
        String suggestion,
        LlmUsage usage) {

    public AnswerResult {
        hits = hits == null ? List.of() : List.copyOf(hits);
    }

    public AnswerResult(Source source, String answer, List<FaqHit> hits, String traceId, long costMs) {
        this(source, answer, hits, traceId, costMs, null, null);
    }

    public AnswerResult(
            Source source, String answer, List<FaqHit> hits, String traceId, long costMs, String suggestion) {
        this(source, answer, hits, traceId, costMs, suggestion, null);
    }

    public AnswerResult withCostMs(long newCostMs) {
        return new AnswerResult(source, answer, hits, traceId, newCostMs, suggestion, usage);
    }

    /** 是否命中结构化 FAQ（用于统计命中率）。 */
    public boolean hit() {
        return source == Source.FAQ;
    }

    public enum Source {
        FAQ,
        GENERATED,
        CHITCHAT,
        FALLBACK,
        REJECTED
    }
}
