package com.faqplatform.plugin.vector;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * 语义召回插件配置。
 *
 * @param enabled   是否装配。默认关闭：没有 embedding 服务的部署不该因为多引一个模块就启动失败
 * @param baseUrl   OpenAI 兼容 embedding 服务地址（含版本段），如 https://api.openai.com/v1
 * @param apiKey    密钥，通过环境变量注入，不入库
 * @param model     embedding 模型名
 * @param timeoutMs 单次请求超时。超过这个时间宁可降级到内存插件
 * @param minScore  向量余弦分数下限，低于该值的候选丢弃。语义相似度通常在 0.6 以上才有意义
 * @param batchSize 构建索引时一次请求最多携带的文本条数，避免超长请求体
 */
@ConfigurationProperties(prefix = "faq.plugin.vector")
public record VectorSearchProperties(
        @DefaultValue("false") boolean enabled,
        @DefaultValue("https://api.openai.com/v1") String baseUrl,
        @DefaultValue("") String apiKey,
        @DefaultValue("text-embedding-3-small") String model,
        @DefaultValue("5000") int timeoutMs,
        @DefaultValue("0.6") double minScore,
        @DefaultValue("32") int batchSize) {}
