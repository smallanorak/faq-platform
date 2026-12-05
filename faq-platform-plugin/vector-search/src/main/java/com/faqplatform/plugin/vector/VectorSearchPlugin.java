package com.faqplatform.plugin.vector;

import com.faqplatform.core.event.FaqChangedEvent;
import com.faqplatform.core.exception.PluginException;
import com.faqplatform.core.model.FaqDoc;
import com.faqplatform.core.model.FaqHit;
import com.faqplatform.core.model.SearchRequest;
import com.faqplatform.core.repository.FaqStore;
import com.faqplatform.core.spi.SearchIndexInvalidator;
import com.faqplatform.core.spi.SearchPlugin;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * 语义召回插件：内部持有 OpenAI 兼容 embedding 客户端 + 每租户内存向量索引。
 *
 * <p>order=1，装配并启用后优先于字面召回（memory=10 / es=5）。embedding 服务不可用时
 * {@link #supports} 在 {@value #DOWN_COOLDOWN_MS} 毫秒内返回 false，由 {@code AnswerPipeline}
 * 自动落到下一个插件；触发故障的那一次直接失败，不在请求线程内重试。</p>
 *
 * <p>首次查询会为租户全量构建向量索引，之后靠 {@link #onFaqChanged} 增量同步。
 * 索引构建失败不会留半成品：只记录 WARN 并冷却，下一次查询重新尝试。</p>
 */
public class VectorSearchPlugin implements SearchPlugin, SearchIndexInvalidator {

    private static final Logger log = LoggerFactory.getLogger(VectorSearchPlugin.class);

    /** embedding 服务故障后的冷却时间：这段时间内 supports=false，让 Pipeline 直接选下一个插件。 */
    static final long DOWN_COOLDOWN_MS = 30_000L;

    private final VectorEmbeddingClient client;
    private final FaqStore faqStore;
    private final double minScore;
    private final int batchSize;

    private final Map<Long, TenantVectorIndex> indexes = new ConcurrentHashMap<>();

    /** 已完成首次向量索引构建的租户。 */
    private final Set<Long> ready = ConcurrentHashMap.newKeySet();

    /** 正在构建的租户，避免同一个租户的并发请求重复全量构建。 */
    private final Set<Long> bootstrapping = ConcurrentHashMap.newKeySet();

    private volatile long downUntil;

    public VectorSearchPlugin(VectorEmbeddingClient client, FaqStore faqStore, double minScore, int batchSize) {
        this.client = client;
        this.faqStore = faqStore;
        this.minScore = minScore;
        this.batchSize = batchSize;
    }

    @Override
    public String name() {
        return "vector";
    }

    @Override
    public int order() {
        return 1;
    }

    @Override
    public boolean supports(SearchRequest request) {
        return request.question() != null && !request.question().isBlank() && System.currentTimeMillis() >= downUntil;
    }

    @Override
    public List<FaqHit> search(SearchRequest request) {
        try {
            ensureReady(request.tenantId());
            float[] query = client.embed(request.question());
            TenantVectorIndex index = indexes.get(request.tenantId());
            List<TenantVectorIndex.Scored> scored = index.search(query, request.categoryId());
            List<FaqHit> hits = scored.stream()
                    .filter(item -> item.score() >= minScore)
                    .sorted((left, right) -> Double.compare(right.score(), left.score()))
                    .limit(request.topK())
                    .map(item -> new FaqHit(
                            item.entry().faqId(),
                            item.entry().question(),
                            item.entry().answer(),
                            round(item.score()),
                            item.entry().synonym() ? "synonym" : "question"))
                    .toList();
            downUntil = 0L;
            return hits;
        } catch (Exception ex) {
            downUntil = System.currentTimeMillis() + DOWN_COOLDOWN_MS;
            throw new PluginException(name(), "向量召回失败：" + ex.getMessage(), ex);
        }
    }

    /**
     * 事务提交后再同步索引：写事务回滚时不该把变更写进向量索引。
     * 同步失败只记日志：索引落后可以补同步，业务事务失败无法回滚。
     */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onFaqChanged(FaqChangedEvent event) {
        invalidate(event.tenantId(), event.faqId());
    }

    @Override
    public void invalidate(Long tenantId) {
        if (tenantId != null) {
            indexes.remove(tenantId);
            ready.remove(tenantId);
            log.debug("[tenant={}] 向量索引已整体失效", tenantId);
        }
    }

    @Override
    public void invalidate(Long tenantId, Long faqId) {
        if (tenantId == null) {
            return;
        }
        if (faqId == null) {
            invalidate(tenantId);
            return;
        }
        TenantVectorIndex index = indexes.get(tenantId);
        if (index == null) {
            return;
        }
        try {
            faqStore.findById(tenantId, faqId)
                    .filter(doc -> doc.status() == FaqDoc.Status.PUBLISHED)
                    .ifPresentOrElse(doc -> update(index, doc), () -> index.remove(faqId));
        } catch (RuntimeException ex) {
            // 单条重嵌入失败：退化为整租户失效，下次查询全量重建，避免长期持有过期向量
            log.warn("[tenant={}] 向量单条同步失败 faqId={}：{}", tenantId, faqId, ex.getMessage());
            invalidate(tenantId);
        }
    }

    private void update(TenantVectorIndex index, FaqDoc doc) {
        List<String> texts = TenantVectorIndex.textsOf(doc);
        List<float[]> vectors = client.embedBatch(texts, batchSize);
        index.put(doc, vectors);
    }

    private void ensureReady(Long tenantId) {
        if (ready.contains(tenantId)) {
            return;
        }
        // 另一个线程正在构建：本次直接查，可能查到部分数据，比排队等构建完更快返回
        if (!bootstrapping.add(tenantId)) {
            return;
        }
        try {
            indexes.computeIfAbsent(tenantId, this::build);
            ready.add(tenantId);
        } finally {
            bootstrapping.remove(tenantId);
        }
    }

    private TenantVectorIndex build(Long tenantId) {
        List<FaqDoc> docs = faqStore.listPublished(tenantId);
        List<String> texts = new ArrayList<>();
        for (FaqDoc doc : docs) {
            texts.addAll(TenantVectorIndex.textsOf(doc));
        }
        if (texts.isEmpty()) {
            log.info("[tenant={}] 无已发布 FAQ，跳过向量索引构建", tenantId);
            return new TenantVectorIndex();
        }
        List<float[]> vectors = client.embedBatch(texts, batchSize);
        TenantVectorIndex index = new TenantVectorIndex();
        int cursor = 0;
        for (FaqDoc doc : docs) {
            List<String> docTexts = TenantVectorIndex.textsOf(doc);
            index.put(doc, new ArrayList<>(vectors.subList(cursor, cursor + docTexts.size())));
            cursor += docTexts.size();
        }
        log.info("[tenant={}] 构建向量索引，FAQ 条数={}", tenantId, index.size());
        return index;
    }

    private double round(double value) {
        return Math.round(value * 1000D) / 1000D;
    }
}
