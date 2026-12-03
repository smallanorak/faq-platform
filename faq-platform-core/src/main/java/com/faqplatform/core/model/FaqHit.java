package com.faqplatform.core.model;

/**
 * 单条召回结果。
 *
 * @param faqId      FAQ 主键
 * @param question   命中的标准问题
 * @param answer     答案内容
 * @param score      相似度分数，取值 [0,1]
 * @param matchedBy  命中方式：question / synonym / hybrid
 */
public record FaqHit(
        Long faqId,
        String question,
        String answer,
        double score,
        String matchedBy) {

    public FaqHit withScore(double newScore) {
        return new FaqHit(faqId, question, answer, newScore, matchedBy);
    }
}
