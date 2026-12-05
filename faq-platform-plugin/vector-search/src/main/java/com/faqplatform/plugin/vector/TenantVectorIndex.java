package com.faqplatform.plugin.vector;

import com.faqplatform.core.model.FaqDoc;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 单租户内存向量索引。
 *
 * <p>每条已发布 FAQ 拆成「标准问题 + 全部同义问法」多份向量分别存放，
 * 命中同义问法时 {@code matchedBy} 标记为 {@code synonym}，与字面召回的语义对齐。
 * 按 faqId 分组、不可变列表整体替换：变更一条 FAQ 只替换它自己的一组向量。</p>
 *
 * <p>读路径用 {@link ConcurrentHashMap} 的弱一致性遍历，正在查询的线程最多看到
 * 「变更前或变更后」的某一版，不会读到半条记录。</p>
 */
final class TenantVectorIndex {

    private final Map<Long, List<VectorEntry>> byFaqId = new ConcurrentHashMap<>();

    /**
     * 写入或替换一条 FAQ。
     *
     * @param vectors 与 {@code doc} 的「标准问题 + 同义问法」逐条对应的向量，长度必须一致
     */
    void put(FaqDoc doc, List<float[]> vectors) {
        if (doc == null || doc.id() == null) {
            return;
        }
        List<String> texts = textsOf(doc);
        if (texts.size() != vectors.size()) {
            throw new IllegalArgumentException("向量条数与文本条数不一致");
        }
        List<VectorEntry> entries = new ArrayList<>(texts.size());
        for (int i = 0; i < texts.size(); i++) {
            entries.add(new VectorEntry(
                    doc.id(),
                    doc.question(),
                    doc.answer(),
                    texts.get(i),
                    doc.categoryId(),
                    doc.weight(),
                    i > 0,
                    vectors.get(i)));
        }
        byFaqId.put(doc.id(), List.copyOf(entries));
    }

    /** 下线或删除一条 FAQ。 */
    void remove(Long faqId) {
        if (faqId != null) {
            byFaqId.remove(faqId);
        }
    }

    int size() {
        return byFaqId.size();
    }

    /** 返回「标准问题 + 全部非空同义问法」的有序文本列表。 */
    static List<String> textsOf(FaqDoc doc) {
        List<String> texts = new ArrayList<>();
        texts.add(doc.question());
        for (String synonym : doc.synonyms()) {
            if (synonym != null && !synonym.isBlank()) {
                texts.add(synonym);
            }
        }
        return texts;
    }

    List<Scored> search(float[] query, Long categoryId) {
        if (query == null || query.length == 0) {
            return List.of();
        }
        List<Scored> result = new ArrayList<>();
        for (List<VectorEntry> group : byFaqId.values()) {
            for (VectorEntry entry : group) {
                if (categoryId != null && !categoryId.equals(entry.categoryId())) {
                    continue;
                }
                double score = cosine(query, entry.vector());
                if (score > 0) {
                    result.add(new Scored(entry, score));
                }
            }
        }
        return result;
    }

    /** 余弦相似度，取值 [-1,1]；向量为空或模长为 0 时返回 0。 */
    static double cosine(float[] left, float[] right) {
        if (left == null || right == null || left.length == 0 || left.length != right.length) {
            return 0;
        }
        double dot = 0;
        double leftNorm = 0;
        double rightNorm = 0;
        for (int i = 0; i < left.length; i++) {
            dot += (double) left[i] * right[i];
            leftNorm += (double) left[i] * left[i];
            rightNorm += (double) right[i] * right[i];
        }
        if (leftNorm == 0 || rightNorm == 0) {
            return 0;
        }
        return dot / (Math.sqrt(leftNorm) * Math.sqrt(rightNorm));
    }

    record VectorEntry(
            Long faqId,
            String question,
            String answer,
            String aliasText,
            Long categoryId,
            int weight,
            boolean synonym,
            float[] vector) {}

    record Scored(VectorEntry entry, double score) {}
}
