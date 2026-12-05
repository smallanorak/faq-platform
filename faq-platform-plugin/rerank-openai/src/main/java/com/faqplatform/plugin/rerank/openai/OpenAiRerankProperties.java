package com.faqplatform.plugin.rerank.openai;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * OpenAI 兼容 embedding 服务的重排配置。DeepSeek / Qwen / 豆包 / 本地 bge 暴露的
 * {@code /embeddings} 端点都能接，改 {@code base-url} 与 {@code model} 即可。
 *
 * @param enabled   是否启用；默认关闭，避免未配密钥时产生请求
 * @param baseUrl   服务地址（含版本段）
 * @param apiKey    密钥，通过环境变量注入，不入库
 * @param model     embedding 模型名
 * @param timeoutMs 单次请求超时
 */
@ConfigurationProperties(prefix = "faq.plugin.rerank.openai")
public record OpenAiRerankProperties(
        @DefaultValue("false") boolean enabled,
        @DefaultValue("https://api.openai.com/v1") String baseUrl,
        @DefaultValue("") String apiKey,
        @DefaultValue("text-embedding-3-small") String model,
        @DefaultValue("5000") int timeoutMs) {}
