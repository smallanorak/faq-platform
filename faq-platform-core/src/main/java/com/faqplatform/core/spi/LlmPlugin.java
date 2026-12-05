package com.faqplatform.core.spi;

import com.faqplatform.core.model.LlmRequest;

import java.util.function.Consumer;

/**
 * 大模型插件。返回 null 或空串表示生成失败，由 Pipeline 降级为兜底答案。
 */
public interface LlmPlugin extends FaqPlugin {

    String generate(LlmRequest request);

    /**
     * 流式生成：每产出一段增量文本调用一次 {@code onDelta}。
     *
     * <p>默认实现退化为一次性生成——不支持流式的插件不必额外实现，接入层的流式接口
     * 仍会先调本方法再补发整段内容，调用方看到的是一次性返回。</p>
     */
    default void generateStream(LlmRequest request, Consumer<String> onDelta) {
        String answer = generate(request);
        if (answer != null && !answer.isEmpty()) {
            onDelta.accept(answer);
        }
    }

    /** 是否真正支持增量输出。接入层据此决定流式接口是否可用。 */
    default boolean streaming() {
        return false;
    }
}
