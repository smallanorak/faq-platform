package com.faqplatform.plugin.llm.openai;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * OpenAI 兼容协议插件的配置。DeepSeek / Qwen / 豆包 / 本地 vLLM 只要是同一套
 * {@code /chat/completions} 协议，改 {@code base-url} 与 {@code model} 即可。
 *
 * @param enabled          是否启用；默认关闭，避免未配密钥时产生请求
 * @param baseUrl          服务地址（含版本段），如 https://api.deepseek.com/v1
 * @param apiKey           密钥，通过环境变量注入，不入库
 * @param model            模型名
 * @param timeoutMs        单次生成超时
 * @param maxTokens        默认 token 上限，请求里带时以请求为准
 * @param temperature      采样温度，问答场景取低值减少发挥
 * @param systemPrompt     系统提示词；请求里带了就以请求为准
 * @param maxContextItems  注入提示词的候选条数
 * @param maxContextChars  每条候选答案截断长度
 * @param historyChars     历史轮次中每条答案的截断长度
 * @param reportUsage      是否请求服务端在流末尾回传 token 用量（stream_options.include_usage）
 * @param connectTimeoutMs 建立连接超时；与读超时分开，网关不可达时快速失败，不再等满整个 timeout-ms
 */
@ConfigurationProperties(prefix = "faq.plugin.llm.openai")
public record OpenAiLlmProperties(
        @DefaultValue("false") boolean enabled,
        @DefaultValue("https://api.openai.com/v1") String baseUrl,
        @DefaultValue("") String apiKey,
        @DefaultValue("gpt-4o-mini") String model,
        @DefaultValue("15000") int timeoutMs,
        @DefaultValue("512") int maxTokens,
        @DefaultValue("0.2") double temperature,
        @DefaultValue(DEFAULT_SYSTEM_PROMPT) String systemPrompt,
        @DefaultValue("3") int maxContextItems,
        @DefaultValue("600") int maxContextChars,
        @DefaultValue("200") int historyChars,
        @DefaultValue("true") boolean reportUsage,
        @DefaultValue("3000") int connectTimeoutMs) {

    /**
     * 内置默认提示词。yml 里把 system-prompt 写成环境变量占位（默认空串）时，
     * 空值会覆盖 record 的默认值，所以插件侧还要再兜一次底。
     */
    public static final String DEFAULT_SYSTEM_PROMPT =
            "你是企业知识库问答助手。只依据给定的参考资料回答；" + "资料没有覆盖的内容，直接说明没有找到，不要编造。回答保持在 200 字以内。";
}
