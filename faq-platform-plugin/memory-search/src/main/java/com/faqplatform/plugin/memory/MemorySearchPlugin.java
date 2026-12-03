package com.faqplatform.plugin.memory;

import com.faqplatform.core.event.FaqChangedEvent;
import com.faqplatform.core.model.FaqHit;
import com.faqplatform.core.model.SearchRequest;
import com.faqplatform.core.repository.FaqStore;
import com.faqplatform.core.spi.SearchPlugin;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Lite 模式内存召回插件。
 * <p>按租户分别建索引，租户 FAQ 变更时整体失效并惰性重建。
 * 多实例部署下各节点各自持有索引，需配合 FAQ 变更广播（后续接入消息总线）。</p>
 */
public class MemorySearchPlugin implements SearchPlugin {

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
                .map(item -> new FaqHit(item.entry().faqId(), item.entry().question(), item.entry().answer(),
                        round(item.score()), item.entry().synonym() ? "synonym" : "question"))
                .toList();
    }

    @EventListener
    public void onFaqChanged(FaqChangedEvent event) {
        indexes.remove(event.tenantId());
        log.debug("[tenant={}] FAQ 变更，内存索引已失效：faqId={} type={}",
                event.tenantId(), event.faqId(), event.type());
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
