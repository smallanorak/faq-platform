package com.faqplatform.core.spi;

import java.util.Optional;

/**
 * 闲聊问答插件。独立于专业 FAQ 召回的低优先级匹配，用于「你好 / 谢谢 / 在吗」这类寒暄。
 * <p>Pipeline 在未命中 FAQ 且不生成时尝试一次闲聊；实现缺失或未命中都回落兜底话术。</p>
 */
public interface ChitchatPlugin extends FaqPlugin {

    /**
     * 命中闲聊时返回回复，未命中返回 {@link Optional#empty()}。
     * 任何异常都应由 Pipeline 捕获并视为未命中，不得让一次问答失败。
     */
    Optional<String> match(long tenantId, String question);
}
