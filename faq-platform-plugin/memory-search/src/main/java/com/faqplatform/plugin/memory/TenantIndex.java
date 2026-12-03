package com.faqplatform.plugin.memory;

import com.faqplatform.core.model.FaqDoc;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 单租户内存索引。字符二元组 Jaccard 相似度，适合 Lite 模式的千级 FAQ。
 */
final class TenantIndex {

    private static final java.util.regex.Pattern WHITESPACE = java.util.regex.Pattern.compile("\\s+");

    private final List<Entry> entries;

    TenantIndex(List<FaqDoc> docs) {
        List<Entry> list = new ArrayList<>(docs.size());
        for (FaqDoc doc : docs) {
            list.add(new Entry(doc.id(), doc.question(), doc.answer(), doc.question(),
                    grams(doc.question()), doc.categoryId(), doc.weight(), false));
            for (String synonym : doc.synonyms()) {
                if (synonym == null || synonym.isBlank()) {
                    continue;
                }
                list.add(new Entry(doc.id(), doc.question(), doc.answer(), synonym,
                        grams(synonym), doc.categoryId(), doc.weight(), true));
            }
        }
        this.entries = List.copyOf(list);
    }

    List<Scored> search(String question, Long categoryId) {
        String normalized = question.toLowerCase(Locale.ROOT);
        Set<String> queryGrams = grams(normalized);
        List<Scored> result = new ArrayList<>();
        for (Entry entry : entries) {
            if (categoryId != null && !categoryId.equals(entry.categoryId())) {
                continue;
            }
            double score = score(normalized, queryGrams, entry);
            if (score > 0) {
                result.add(new Scored(entry, score));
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
        double boosted = jaccard + entry.weight() * 0.001;
        return Math.min(0.95, boosted);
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
