package com.faqplatform.core.spi;

import java.util.ArrayList;
import java.util.List;

/**
 * 向量化插件。未配置时 RAG 档自动降级为关键词召回。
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
