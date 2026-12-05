package com.faqplatform.plugin.es;

import com.faqplatform.core.event.FaqChangedEvent;
import com.faqplatform.core.exception.PluginException;
import com.faqplatform.core.model.FaqDoc;
import com.faqplatform.core.model.FaqHit;
import com.faqplatform.core.model.SearchRequest;
import com.faqplatform.core.repository.FaqStore;
import com.faqplatform.core.spi.SearchIndexInvalidator;
import com.faqplatform.core.spi.SearchPlugin;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Elasticsearch 召回插件。
 *
 * <p>与内存插件（order=10）相比这里 order=5，装配后优先命中 ES；ES 不可用时
 * {@link #supports} 会在 {@value #DOWN_COOLDOWN_MS} 毫秒内返回 false，
 * 由 {@code AnswerPipeline} 自动落到下一个插件。降级是「下一次请求」生效，
 * 触发故障的那一次仍然会失败——这是刻意取舍：与其在请求线程里重试两次、把超时翻倍，
 * 不如让第一次快失败、后续请求走备用链路。</p>
 *
 * <p>首次查询会检查索引是否存在、为空则从 {@link FaqStore} 全量导入。导入只做一次，
 * 之后靠 {@link #onFaqChanged} 增量同步；索引被外部清空不会自动重建，需要重启或调失效接口。</p>
 */
public class EsSearchPlugin implements SearchPlugin, SearchIndexInvalidator {

    private static final Logger log = LoggerFactory.getLogger(EsSearchPlugin.class);

    /** ES 故障后的冷却时间：这段时间内 supports=false，让 Pipeline 直接选下一个插件。 */
    static final long DOWN_COOLDOWN_MS = 30_000L;

    private final EsClient client;
    private final FaqStore faqStore;
    private final double minScore;
    private final int batchSize;

    /** 已完成「索引存在性检查 + 首次导入」的租户。 */
    private final Set<Long> ready = ConcurrentHashMap.newKeySet();

    /** 正在导入的租户，避免同一个租户的并发请求重复全量导入。 */
    private final Set<Long> bootstrapping = ConcurrentHashMap.newKeySet();

    private volatile long downUntil;

    public EsSearchPlugin(EsClient client, FaqStore faqStore, double minScore, int batchSize) {
        this.client = client;
        this.faqStore = faqStore;
        this.minScore = minScore;
        this.batchSize = batchSize;
    }

    @Override
    public String name() {
        return "es";
    }

    @Override
    public int order() {
        return 5;
    }

    @Override
    public boolean supports(SearchRequest request) {
        return request.question() != null
                && !request.question().isBlank()
                && System.currentTimeMillis() >= downUntil;
    }

    @Override
    public List<FaqHit> search(SearchRequest request) {
        try {
            ensureReady(request.tenantId());
            List<FaqHit> hits = client.search(request.tenantId(), request, minScore);
            downUntil = 0L;
            return hits;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new PluginException(name(), "ES 检索被中断", ex);
        } catch (Exception ex) {
            downUntil = System.currentTimeMillis() + DOWN_COOLDOWN_MS;
            throw new PluginException(name(), "ES 检索失败：" + ex.getMessage(), ex);
        }
    }

    /**
     * 事务提交后再同步索引：写事务回滚时不该把文档写进 ES。
     * 同步失败只记日志——索引落后一条 FAQ 是可修的，把业务事务带崩不可修。
     */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onFaqChanged(FaqChangedEvent event) {
        invalidate(event.tenantId(), event.faqId());
    }

    /**
     * 整租户失效。ES 索引是跨实例共享的存储，不是本地缓存，这里不能删索引：
     * 一个实例的集群广播会把所有实例正在用的索引一起清掉。只清本进程的就绪标记，
     * 让下一次查询重新确认索引存在。
     */
    @Override
    public void invalidate(Long tenantId) {
        if (tenantId != null) {
            ready.remove(tenantId);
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
        try {
            faqStore.findById(tenantId, faqId)
                    .filter(doc -> doc.status() == FaqDoc.Status.PUBLISHED)
                    .ifPresentOrElse(doc -> write(tenantId, doc), () -> remove(tenantId, faqId));
        } catch (RuntimeException ex) {
            log.warn("[tenant={}] 索引同步失败 faqId={}：{}", tenantId, faqId, ex.getMessage());
        }
    }

    private void ensureReady(Long tenantId) throws Exception {
        if (ready.contains(tenantId)) {
            return;
        }
        // 另一个线程正在导入：本次直接查，可能查到部分数据，比排队等导入完更快返回
        if (!bootstrapping.add(tenantId)) {
            return;
        }
        try {
            client.ensureIndex(tenantId);
            if (client.count(tenantId) == 0) {
                List<FaqDoc> docs = faqStore.listPublished(tenantId);
                int indexed = client.bulk(tenantId, docs, batchSize);
                log.info("[tenant={}] ES 索引为空，已全量导入 {} 条", tenantId, indexed);
            }
            ready.add(tenantId);
        } finally {
            bootstrapping.remove(tenantId);
        }
    }

    private void write(Long tenantId, FaqDoc doc) {
        try {
            client.indexDoc(tenantId, doc);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            log.warn("[tenant={}] 索引写入被中断 faqId={}", tenantId, doc.id());
        } catch (Exception ex) {
            log.warn("[tenant={}] 索引写入失败 faqId={}：{}", tenantId, doc.id(), ex.getMessage());
        }
    }

    private void remove(Long tenantId, Long faqId) {
        try {
            client.deleteDoc(tenantId, faqId);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            log.warn("[tenant={}] 索引删除被中断 faqId={}", tenantId, faqId);
        } catch (Exception ex) {
            log.warn("[tenant={}] 索引删除失败 faqId={}：{}", tenantId, faqId, ex.getMessage());
        }
    }
}
