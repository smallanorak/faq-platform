package com.faqplatform.core.spi;

import java.util.ArrayList;
import java.util.List;

/**
 * 向量化插件：把文本转成向量，供向量召回使用。
 *
 * <p><b>当前状态：已注册进 {@code PluginRegistry}，但未接入 {@code AnswerPipeline}。</b>
 * 本仓库没有任何实现，{@code /capabilities} 如实回 {@code embedding=false}。
 * 向量召回在上游由 {@code SearchPlugin} 自己完成——一个 vector-search 插件内部持有 embedding 模型，
 * 不需要平台注入；只有「多个召回插件共用同一个 embedding 服务」时才需要这一层。</p>
 *
 * <p>该接口是唯一的「平台级共享向量服务」扩展位；未实现时能力矩阵恒为 {@code embedding=false}。</p>
 */
public interface EmbeddingPlugin extends FaqPlugin {

    float[] embed(String text);

    default List<float[]> embedBatch(List<String> texts) {
        List<float[]> vectors = new ArrayList<>(texts.size());
        for (String text : texts) {
            vectors.add(embed(text));
        }
        return vectors;
    }

    /** 向量维度，用于建集合前的校验。 */
    default int dimension() {
        return 0;
    }
}
