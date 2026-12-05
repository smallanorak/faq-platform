package com.faqplatform.plugin.memory;

import com.faqplatform.core.event.FaqChangedEvent;
import com.faqplatform.core.model.FaqHit;
import com.faqplatform.core.model.SearchRequest;
import com.faqplatform.core.repository.FaqStore;
import com.faqplatform.core.spi.SearchIndexInvalidator;
import com.faqplatform.core.spi.SearchPlugin;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * Lite 模式内存召回插件。
 * <p>按租户分别建索引。变更优先按 faqId 增量更新（只替换/移除这一条），
 * 取不到具体 id 或跨版本广播时退化为整租户失效并惰性重建。
 * 本进程的变更由 {@link FaqChangedEvent} 触发；其他实例的变更由集群广播回调。</p>
 */
public class MemorySearchPlugin implements SearchPlugin, SearchIndexInvalidator {

    private static final Logger log = LoggerFactory.getLogger(MemorySearchPlugin.class);

    private final FaqStore faqStore;
    private final double minScore;
    private final Map<Long, TenantIndex> indexes = new ConcurrentHashMap<>();

    public MemorySearchPlugin(FaqStore faqStore, double minScore) {
        this.faqStore = faqStore;
        this.minScore = minScore;
    }

    @Override
    public String name() {
        return "memory";
    }

    @Override
    public int order() {
        return 10;
    }

    @Override
    public List<FaqHit> search(SearchRequest request) {
        TenantIndex index = indexes.computeIfAbsent(request.tenantId(), this::load);
        List<TenantIndex.Scored> scored = index.search(request.question(), request.categoryId());
        return scored.stream()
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
    }

    /**
     * 事务提交后再失效索引：避免在写事务未提交时加载到旧快照，
     * 或在事务回滚后留下与库不一致的索引。无事务上下文时（如单元测试）直接执行。
     */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onFaqChanged(FaqChangedEvent event) {
        invalidate(event.tenantId(), event.faqId());
        log.debug("[tenant={}] FAQ 变更，内存索引已更新：faqId={} type={}", event.tenantId(), event.faqId(), event.type());
    }

    @Override
    public void invalidate(Long tenantId) {
        if (tenantId != null) {
            indexes.remove(tenantId);
            log.debug("[tenant={}] 索引已整体失效", tenantId);
        }
    }

    /**
     * 增量失效：索引已存在时只替换/移除这一条，避免"改一条 FAQ 就丢掉整个租户索引"。
     * 索引尚未构建时无需处理——下次查询会按最新数据构建。
     */
    @Override
    public void invalidate(Long tenantId, Long faqId) {
        if (tenantId == null) {
            return;
        }
        if (faqId == null) {
            invalidate(tenantId);
            return;
        }
        TenantIndex index = indexes.get(tenantId);
        if (index == null) {
            return;
        }
        faqStore.findById(tenantId, faqId).ifPresentOrElse(index::put, () -> index.remove(faqId));
        log.debug("[tenant={}] 索引单条更新：faqId={} 当前条数={}", tenantId, faqId, index.size());
    }

    private TenantIndex load(Long tenantId) {
        List<com.faqplatform.core.model.FaqDoc> docs = faqStore.listPublished(tenantId);
        log.info("[tenant={}] 构建内存索引，FAQ 条数={}", tenantId, docs.size());
        return new TenantIndex(docs);
    }

    private double round(double value) {
        return Math.round(value * 1000D) / 1000D;
    }
}
