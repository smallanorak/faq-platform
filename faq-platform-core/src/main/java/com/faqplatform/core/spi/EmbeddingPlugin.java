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
 * <p>保留而不删掉，是因为它是唯一一个「平台级共享向量服务」的扩展位；
 * 但绝不能在能力矩阵上假装它已经在链路上。</p>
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
