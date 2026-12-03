package com.faqplatform.core.config;

/**
 * 三种运行模式。装配由 {@code @ConditionalOnProperty} 控制，业务代码不得按模式硬分支。
 */
public enum FaqMode {

    /** 轻量：MySQL + 内存召回，无 ES / 无向量库 / 无大模型。 */
    LITE,

    /** 标准：MySQL + Redis + Elasticsearch 关键词召回。 */
    STANDARD,

    /** 增强：ES + 向量 + Embedding + LLM + 重排，混合召回。 */
    RAG
}
