package com.faqplatform.core.spi;

import com.faqplatform.core.model.LlmCompletion;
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

    /**
     * 生成并带回 token 用量，Pipeline 走这一条以写入计量。
     *
     * <p>{@code onDelta} 为 null 表示只要最终文本；非 null 时边生成边回调。
     * 默认实现基于 {@link #generate} / {@link #generateStream}，用量为 null——
     * 不解析用量的插件无需改动，只是计量列留空。</p>
     */
    default LlmCompletion complete(LlmRequest request, Consumer<String> onDelta) {
        StringBuilder answer = new StringBuilder();
        if (onDelta == null) {
            String text = generate(request);
            if (text != null) {
                answer.append(text);
            }
        } else {
            generateStream(request, delta -> {
                answer.append(delta);
                onDelta.accept(delta);
            });
        }
        return new LlmCompletion(answer.toString(), null);
    }

    /** 是否真正支持增量输出。接入层据此决定流式接口是否可用。 */
    default boolean streaming() {
        return false;
    }

    /**
     * 该租户当前是否有可用的生成能力。
     *
     * <p>默认等于全局 {@link #enabled()}；支持租户自有模型的实现可在租户配置可用时返回
     * true，这样平台默认未接入生成链路时，租户自己配好的模型仍能真正参与问答。</p>
     */
    default boolean availableFor(Long tenantId) {
        return enabled();
    }

    /**
     * 该租户是否显式配置了自有模型。
     *
     * <p>Pipeline 用它判断「全局生成开关关闭时是否仍按租户配置生成」：平台开关是运维默认，
     * 租户在门户里主动配好模型则视为该租户已选择生成。</p>
     */
    default boolean tenantConfigured(Long tenantId) {
        return false;
    }
}
