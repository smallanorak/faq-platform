package com.faqplatform.core.model;

/**
 * 召回请求。租户维度为必填，任何插件实现都不得跨租户召回。
 *
 * @param tenantId   租户 ID
 * @param question   归一化后的问题
 * @param topK       返回条数上限
 * @param threshold  命中阈值（低于该分数的结果不直接作为答案）
 * @param categoryId 可选的分类过滤
 * @param traceId    链路追踪 ID
 */
public record SearchRequest(
        Long tenantId,
        String question,
        int topK,
        double threshold,
        Long categoryId,
        String traceId) {
}
