package com.faqplatform.core.pipeline;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Pipeline 编排配置。每个步骤都可独立开关，关闭后必须有无副作用的默认行为。
 *
 * @param defaultTopK         默认召回条数
 * @param recallFactor        开启重排时的候选放大倍数（召回池 = topK * factor），重排后再截断
 * @param defaultThreshold    默认命中阈值（低于阈值不直接作为答案）。0.35 对应 memory 插件的
 *                            「0.55 单字余弦 + 0.45 二元组 Dice」打分，跨主题相似度实测在 0.2 以下
 * @param timeoutMs           预期耗时上限，超出仅告警（硬超时在接入层用 Future 控制）
 * @param maxQuestionLength   问题长度上限
 * @param fallbackAnswer      兜底话术
 * @param steps               步骤开关
 */
@ConfigurationProperties(prefix = "faq.pipeline")
public record PipelineProperties(
        @DefaultValue("5") int defaultTopK,
        @DefaultValue("3") int recallFactor,
        @DefaultValue("0.35") double defaultThreshold,
        @DefaultValue("3000") int timeoutMs,
        @DefaultValue("500") int maxQuestionLength,
        @DefaultValue("抱歉，我暂时没有找到答案，建议换个说法或联系人工客服。") String fallbackAnswer,
        Steps steps) {

    /**
     * @param filter   是否执行内容过滤
     * @param rerank   是否执行重排
     * @param generate 是否允许调用大模型生成（内网默认关闭，只做 FAQ 直出）
     */
    public record Steps(
            @DefaultValue("true") boolean filter,
            @DefaultValue("false") boolean rerank,
            @DefaultValue("false") boolean generate) {
    }
}
