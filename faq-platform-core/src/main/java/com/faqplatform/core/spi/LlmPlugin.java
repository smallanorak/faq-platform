package com.faqplatform.core.spi;

import com.faqplatform.core.model.LlmRequest;

/**
 * 大模型插件。返回 null 或空串表示生成失败，由 Pipeline 降级为兜底答案。
 */
public interface LlmPlugin extends FaqPlugin {

    String generate(LlmRequest request);
}
