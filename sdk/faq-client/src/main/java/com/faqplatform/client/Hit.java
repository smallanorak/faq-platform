package com.faqplatform.client;

/**
 * 一条召回命中。
 *
 * @param faqId     命中的 FAQ 主键
 * @param question  该 FAQ 的标准问法
 * @param score     相似度分值，{@code 0~1}
 * @param matchedBy 命中方式：{@code exact} 原文、{@code synonym} 同义问法、{@code fuzzy} 模糊
 */
public record Hit(Long faqId, String question, Double score, String matchedBy) {
}
