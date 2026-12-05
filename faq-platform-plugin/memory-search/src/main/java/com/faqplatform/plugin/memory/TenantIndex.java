package com.faqplatform.plugin.memory;

import com.faqplatform.core.model.FaqDoc;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/**
 * 单租户内存索引。
 *
 * <p>相似度由两项合成：IDF 加权的字符余弦（{@value #UNIGRAM_WEIGHT}）与字符二元组 Dice（其余权重）。
 * 只用二元组 Jaccard 时，问句里多一两个字（「入职要带什么材料」对「入职需要哪些材料」）就会把
 * 并集撑大、分数压到 0.2 以下，长问句几乎全部落到兜底；加入按租户内文档频率加权的单字余弦后，
 * 「入职」「材料」这类高频实词得到保留，「怎么」「什么」这类问句骨架因为到处出现而权重接近 0。</p>
 *
 * <p>归一化（去标点空白、去问句骨架词）只作用于召回，不参与 {@code question_hash} 计算，
 * 因此不影响库内唯一索引，也不改变已有数据的判重口径。</p>
 *
 * <p>按 faqId 分组存放，单条 FAQ 变更只替换/移除它自己的那组条目，
 * 不必丢掉整个租户索引再全量重建——5000 条配额下，改一条问题不该让下一次查询扫全表。</p>
 * <p>读路径用 {@link ConcurrentHashMap} 的弱一致性遍历，写入时正在进行的查询最多看到
 * 「变更前或变更后」的某一版，不会读到半条记录（每组是不可变列表整体替换）。</p>
 */
final class TenantIndex {

    private static final Pattern WHITESPACE = Pattern.compile("\\s+");
    private static final Pattern PUNCTUATION = Pattern.compile("[\\p{P}\\p{S}]");

    /**
     * 问句骨架词：只表达「在问」而不携带主题，统一剔除后再比对。
     * 顺序从长到短，避免「怎么办」被「怎么」先切开留下一个孤立的「办」。
     */
    private static final String[] QUESTION_FRAMES = {
        "请问一下", "请问", "咨询一下", "想咨询", "一下", "怎么办", "怎么样", "怎么弄", "怎么", "怎样", "如何", "什么", "哪些", "哪个", "哪里", "在哪", "能不能",
        "能否", "是否", "可以", "吗", "呢", "吧", "啊", "呀", "嘛"
    };

    /** 单字余弦在总分里的权重，其余给二元组 Dice。按 500 条演示语料标定。 */
    private static final double UNIGRAM_WEIGHT = 0.55D;

    /** 单条命中分数上限：算出来的相似度不封顶，但分数只是排序依据，不该出现「接近 1 的猜测」。 */
    private static final double SCORE_CAP = 0.95D;

    private final Map<Long, List<Entry>> byFaqId = new ConcurrentHashMap<>();

    /** 文档频率快照。索引一变即失效，下次查询重建；5000 条重建约毫秒级。 */
    private volatile Idf idf;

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
        entries.add(entryOf(doc, doc.question(), doc.question(), false));
        for (String synonym : doc.synonyms()) {
            if (synonym == null || synonym.isBlank()) {
                continue;
            }
            entries.add(entryOf(doc, doc.question(), synonym, true));
        }
        byFaqId.put(doc.id(), List.copyOf(entries));
        idf = null;
    }

    /** 下线或删除一条 FAQ。 */
    void remove(Long faqId) {
        if (faqId != null && byFaqId.remove(faqId) != null) {
            idf = null;
        }
    }

    int size() {
        return byFaqId.size();
    }

    List<Scored> search(String question, Long categoryId) {
        String normalized = normalize(question);
        Set<String> queryUni = unigrams(normalized);
        Set<String> queryBi = bigrams(normalized);
        if (queryUni.isEmpty()) {
            return List.of();
        }
        Idf weights = idf();
        List<Scored> result = new ArrayList<>();
        for (List<Entry> group : byFaqId.values()) {
            for (Entry entry : group) {
                if (categoryId != null && !categoryId.equals(entry.categoryId())) {
                    continue;
                }
                double score = score(normalized, queryUni, queryBi, entry, weights);
                if (score > 0) {
                    result.add(new Scored(entry, score));
                }
            }
        }
        return result;
    }

    private double score(String query, Set<String> queryUni, Set<String> queryBi, Entry entry, Idf weights) {
        // 归一化后完全相同才算精确命中：标点、语气词、问句骨架词的差异不该拉低分数
        if (!entry.normalized().isEmpty() && entry.normalized().equals(query)) {
            return entry.synonym() ? 0.98D : 1.0D;
        }
        if (entry.bigrams().isEmpty() || queryBi.isEmpty()) {
            return 0;
        }
        double unigram = weightedCosine(queryUni, entry.unigrams(), weights);
        double bigram = dice(queryBi, entry.bigrams());
        double base = UNIGRAM_WEIGHT * unigram + (1 - UNIGRAM_WEIGHT) * bigram;
        if (base <= 0) {
            return 0;
        }
        // 权重只做 ≤1% 的微调：weight 是后台排序字段，不该覆盖相似度本身。
        return Math.min(SCORE_CAP, base + clampWeight(entry.weight()) / 100.0D * 0.01D);
    }

    private static double weightedCosine(Set<String> query, Set<String> doc, Idf weights) {
        if (query.isEmpty() || doc.isEmpty()) {
            return 0;
        }
        double dot = 0;
        double queryNorm = 0;
        for (String gram : query) {
            double w = weights.weight(gram);
            queryNorm += w * w;
            if (doc.contains(gram)) {
                dot += w * w;
            }
        }
        if (queryNorm <= 0 || dot <= 0) {
            return 0;
        }
        double docNorm = 0;
        for (String gram : doc) {
            double w = weights.weight(gram);
            docNorm += w * w;
        }
        return dot / Math.sqrt(queryNorm * docNorm);
    }

    private static double dice(Set<String> a, Set<String> b) {
        if (a.isEmpty() || b.isEmpty()) {
            return 0;
        }
        int intersection = 0;
        for (String gram : a) {
            if (b.contains(gram)) {
                intersection++;
            }
        }
        return intersection == 0 ? 0 : 2.0D * intersection / (a.size() + b.size());
    }

    private Entry entryOf(FaqDoc doc, String question, String aliasText, boolean synonym) {
        String normalized = normalize(aliasText);
        return new Entry(
                doc.id(),
                question,
                doc.answer(),
                aliasText,
                normalized,
                unigrams(normalized),
                bigrams(normalized),
                doc.categoryId(),
                doc.weight(),
                synonym);
    }

    private Idf idf() {
        Idf current = idf;
        if (current != null) {
            return current;
        }
        synchronized (this) {
            if (idf == null) {
                Map<String, Integer> df = new HashMap<>();
                int documents = 0;
                for (List<Entry> group : byFaqId.values()) {
                    for (Entry entry : group) {
                        if (entry.unigrams().isEmpty()) {
                            continue;
                        }
                        documents++;
                        for (String gram : entry.unigrams()) {
                            df.merge(gram, 1, Integer::sum);
                        }
                    }
                }
                idf = new Idf(Map.copyOf(df), documents);
            }
            return idf;
        }
    }

    private static int clampWeight(int weight) {
        return Math.min(100, Math.max(0, weight));
    }

    /**
     * 召回口径的归一化：全角转半角由调用方保证（题干来自库内或请求体，两者同源），
     * 这里负责小写、去标点与空白、去问句骨架词。
     */
    static String normalize(String text) {
        if (text == null) {
            return "";
        }
        String normalized = PUNCTUATION
                .matcher(WHITESPACE.matcher(text.toLowerCase(Locale.ROOT)).replaceAll(""))
                .replaceAll("");
        for (String frame : QUESTION_FRAMES) {
            normalized = normalized.replace(frame, "");
        }
        return normalized;
    }

    /** 单字集合；空串返回空集合。 */
    static Set<String> unigrams(String normalized) {
        if (normalized == null || normalized.isEmpty()) {
            return Set.of();
        }
        Set<String> grams = new HashSet<>();
        for (int i = 0; i < normalized.length(); i++) {
            grams.add(normalized.substring(i, i + 1));
        }
        return grams;
    }

    /** 字符二元组；不足两字时退化为单字。 */
    static Set<String> bigrams(String normalized) {
        if (normalized == null || normalized.isEmpty()) {
            return Set.of();
        }
        Set<String> grams = new HashSet<>();
        if (normalized.length() < 2) {
            grams.add(normalized);
            return grams;
        }
        for (int i = 0; i < normalized.length() - 1; i++) {
            grams.add(normalized.substring(i, i + 2));
        }
        return grams;
    }

    /**
     * 原始文本 → 二元组集合，保留旧的入口签名供测试与调用方使用。
     */
    static Set<String> grams(String text) {
        return bigrams(normalize(text));
    }

    /** 反文档频率：常见字（怎么、什么、的）接近 0，只在一两个条目里出现的实词权重最高。 */
    private record Idf(Map<String, Integer> df, int documents) {

        double weight(String gram) {
            if (documents <= 0) {
                return 1;
            }
            return Math.log(1 + (double) documents / (1 + df.getOrDefault(gram, 0)));
        }
    }

    /**
     * 索引项：一个标准问题 + 一条同义问法。
     *
     * @param aliasText 参与比对的原文（标准问题或其同义问法）
     * @param synonym   是否来自同义问法
     */
    record Entry(
            Long faqId,
            String question,
            String answer,
            String aliasText,
            String normalized,
            Set<String> unigrams,
            Set<String> bigrams,
            Long categoryId,
            int weight,
            boolean synonym) {}

    record Scored(Entry entry, double score) {}
}
