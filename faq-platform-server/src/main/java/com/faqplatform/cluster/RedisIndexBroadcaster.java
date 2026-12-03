package com.faqplatform.cluster;

import com.faqplatform.core.event.FaqChangedEvent;
import com.faqplatform.core.id.SnowflakeIds;
import com.faqplatform.core.spi.SearchIndexInvalidator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.redis.connection.Message;
import org.springframework.data.redis.connection.MessageListener;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import java.nio.charset.StandardCharsets;

/**
 * 跨实例索引失效广播。
 * <p>单实例下每个节点只知道自己改了 FAQ，内存召回索引在别的节点不会刷新，
 * 会出现「A 发布了新 FAQ，B 还在答旧答案」。本类在 FAQ 变更提交后向 Redis 频道广播，
 * 各节点收到后调用本地 {@link SearchIndexInvalidator} 失效索引、下次查询惰性重建。</p>
 * <p>广播失败只告警：索引滞后会随下一次变更或 TTL 恢复，不应影响写请求成功。</p>
 */
public class RedisIndexBroadcaster implements MessageListener {

    /** 集群频道名，变更时需同步所有实例。 */
    public static final String CHANNEL = "faq:index:invalidate";

    private static final Logger log = LoggerFactory.getLogger(RedisIndexBroadcaster.class);

    private final StringRedisTemplate redisTemplate;
    private final ObjectProvider<SearchIndexInvalidator> invalidators;
    /** 实例标识来自 FAQ_INSTANCE_ID（未配置时用主机名-PID），不再随机生成——随机值让配置形同虚设。 */
    private final String instanceId = SnowflakeIds.instanceId();

    public RedisIndexBroadcaster(StringRedisTemplate redisTemplate,
                                 ObjectProvider<SearchIndexInvalidator> invalidators) {
        this.redisTemplate = redisTemplate;
        this.invalidators = invalidators;
    }

    public String instanceId() {
        return instanceId;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onFaqChanged(FaqChangedEvent event) {
        publish(event.tenantId(), event.faqId());
    }

    /**
     * 消息格式 {@code instanceId:tenantId[:faqId]}。带上 faqId 是为了让对端只更新那一条，
     * 而不是丢掉整个租户索引；faqId 缺失（旧消息或整租户失效）时对端退化为整体失效。
     */
    void publish(Long tenantId, Long faqId) {
        if (tenantId == null) {
            return;
        }
        try {
            String payload = instanceId + ":" + tenantId + (faqId == null ? "" : ":" + faqId);
            redisTemplate.convertAndSend(CHANNEL, payload);
        } catch (RuntimeException ex) {
            log.warn("[tenant={}] 索引失效广播失败，其他实例可能短暂使用旧索引：{}",
                    tenantId, ex.getMessage());
        }
    }

    @Override
    public void onMessage(Message message, byte[] pattern) {
        String body = new String(message.getBody(), StandardCharsets.UTF_8);
        int first = body.indexOf(':');
        if (first <= 0) {
            return;
        }
        if (instanceId.equals(body.substring(0, first))) {
            // 自己发的广播，本地已在事件监听里更新过
            return;
        }
        String rest = body.substring(first + 1);
        int second = rest.indexOf(':');
        String tenantPart = second < 0 ? rest : rest.substring(0, second);
        Long tenantId;
        try {
            tenantId = Long.valueOf(tenantPart);
        } catch (NumberFormatException ex) {
            log.warn("忽略无法解析的索引失效消息：{}", body);
            return;
        }
        Long faqId = null;
        if (second >= 0) {
            String faqPart = rest.substring(second + 1);
            if (!faqPart.isBlank()) {
                try {
                    faqId = Long.valueOf(faqPart);
                } catch (NumberFormatException ex) {
                    // 只更新到租户粒度，比整条消息作废安全
                    log.warn("索引失效消息的 faqId 无法解析，按租户整体失效处理：{}", body);
                }
            }
        }
        Long targetFaqId = faqId;
        invalidators.orderedStream().forEach(invalidator -> {
            try {
                invalidator.invalidate(tenantId, targetFaqId);
            } catch (RuntimeException ex) {
                log.warn("[tenant={}] 本地索引失效失败：{}", tenantId, ex.getMessage());
            }
        });
        log.info("[tenant={}] 收到集群索引失效广播，本地索引已更新：faqId={}", tenantId, faqId);
    }
}
