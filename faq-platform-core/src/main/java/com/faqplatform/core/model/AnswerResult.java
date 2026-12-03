package com.faqplatform.core.model;

import java.util.List;

/**
 * 问答最终结果。
 *
 * @param source  答案来源：直接命中 FAQ / 大模型生成 / 兜底 / 被安全策略拒绝
 * @param answer  返回给调用方的答案文本
 * @param hits    召回的候选列表（按分数倒序），便于调用方做二次处理
 * @param traceId 链路 ID，反馈接口凭此回传
 * @param costMs  本次处理耗时
 */
public record AnswerResult(
        Source source,
        String answer,
        List<FaqHit> hits,
        String traceId,
        long costMs) {

    public AnswerResult {
        hits = hits == null ? List.of() : List.copyOf(hits);
    }

    public AnswerResult withCostMs(long newCostMs) {
        return new AnswerResult(source, answer, hits, traceId, newCostMs);
    }

    /** 是否命中结构化 FAQ（用于统计命中率）。 */
    public boolean hit() {
        return source == Source.FAQ;
    }

    public enum Source {
        FAQ, GENERATED, FALLBACK, REJECTED
    }
}
