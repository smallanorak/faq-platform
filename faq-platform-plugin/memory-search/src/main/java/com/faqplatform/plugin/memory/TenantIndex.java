package com.faqplatform.plugin.memory;

import com.faqplatform.core.model.FaqDoc;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 单租户内存索引。字符二元组 Jaccard 相似度，适合 Lite 模式的千级 FAQ。
 * <p>按 faqId 分组存放，单条 FAQ 变更只替换/移除它自己的那组条目，
 * 不必丢掉整个租户索引再全量重建——5000 条配额下，改一条问题不该让下一次查询扫全表。</p>
 * <p>读路径用 {@link ConcurrentHashMap} 的弱一致性遍历，写入时正在进行的查询最多看到
 * 「变更前或变更后」的某一版，不会读到半条记录（每组是不可变列表整体替换）。</p>
 */
final class TenantIndex {

    private static final java.util.regex.Pattern WHITESPACE = java.util.regex.Pattern.compile("\\s+");

    private final Map<Long, List<Entry>> byFaqId = new ConcurrentHashMap<>();

    TenantIndex(List<FaqDoc> docs) {
        for (FaqDoc doc : docs) {
            put(doc);
        }
    }

    /** 新增或替换一条 FAQ（标准问题 + 全部同义问法）。 */
    void put(FaqDoc doc) {
        if (doc == null || doc.id() == null) {
            return;
        }
        List<Entry> entries = new ArrayList<>();
        entries.add(new Entry(doc.id(), doc.question(), doc.answer(), doc.question(),
                grams(doc.question()), doc.categoryId(), doc.weight(), false));
        for (String synonym : doc.synonyms()) {
            if (synonym == null || synonym.isBlank()) {
                continue;
            }
            entries.add(new Entry(doc.id(), doc.question(), doc.answer(), synonym,
                    grams(synonym), doc.categoryId(), doc.weight(), true));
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

    List<Scored> search(String question, Long categoryId) {
        String normalized = question.toLowerCase(Locale.ROOT);
        Set<String> queryGrams = grams(normalized);
        List<Scored> result = new ArrayList<>();
        for (List<Entry> group : byFaqId.values()) {
            for (Entry entry : group) {
                if (categoryId != null && !categoryId.equals(entry.categoryId())) {
                    continue;
                }
                double score = score(normalized, queryGrams, entry);
                if (score > 0) {
                    result.add(new Scored(entry, score));
                }
            }
        }
        return result;
    }

    private double score(String question, Set<String> queryGrams, Entry entry) {
        if (entry.aliasText().equalsIgnoreCase(question)) {
            return entry.synonym() ? 0.98 : 1.0;
        }
        if (entry.grams().isEmpty() || queryGrams.isEmpty()) {
            return 0;
        }
        int intersection = 0;
        for (String gram : queryGrams) {
            if (entry.grams().contains(gram)) {
                intersection++;
            }
        }
        if (intersection == 0) {
            return 0;
        }
        int union = queryGrams.size() + entry.grams().size() - intersection;
        double jaccard = (double) intersection / union;
        // 权重只做 ≤1% 的微调：原来 weight*0.001 时 weight=500 能把任意低相似度条目顶到阈值之上，
        // 等于用一个后台字段覆盖了相似度本身。这里收敛到 [0,100]，最大加成 1%。
        double boosted = jaccard + clampWeight(entry.weight()) / 100.0 * 0.01;
        return Math.min(0.95, boosted);
    }

    private static int clampWeight(int weight) {
        return Math.min(100, Math.max(0, weight));
    }

    /** 单字（长度 &lt; 2）或字符二元组集合。 */
    static Set<String> grams(String text) {
        String normalized = text == null ? "" : WHITESPACE.matcher(text.toLowerCase(Locale.ROOT)).replaceAll("");
        Set<String> grams = new HashSet<>();
        if (normalized.length() < 2) {
            if (!normalized.isEmpty()) {
                grams.add(normalized);
            }
            return grams;
        }
        for (int i = 0; i < normalized.length() - 1; i++) {
            grams.add(normalized.substring(i, i + 2));
        }
        return grams;
    }

    /**
     * 索引项：一个标准问题 + 一条同义问法。
     *
     * @param aliasText 参与比对的文本（标准问题或其同义问法）
     * @param synonym   是否来自同义问法
     */
    record Entry(Long faqId, String question, String answer, String aliasText, Set<String> grams,
                 Long categoryId, int weight, boolean synonym) {
    }

    record Scored(Entry entry, double score) {
    }
}
