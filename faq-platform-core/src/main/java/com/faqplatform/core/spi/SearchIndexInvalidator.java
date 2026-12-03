package com.faqplatform.core.spi;

/**
 * 本地索引失效回调。
 * <p>召回插件在内存里持有租户索引时实现本接口：本进程内的 FAQ 变更由事件直接失效，
 * 其他实例的变更由集群广播（Redis Pub/Sub）回调到这里，避免多实例下「A 改了 B 还答旧答案」。</p>
 * <p>实现必须幂等：同一租户可能被连续失效多次，且要能容忍租户不在本实例索引里。</p>
 */
public interface SearchIndexInvalidator {

    void invalidate(Long tenantId);

    /**
     * 精确失效单条 FAQ。实现方若支持增量更新就只改这一条，否则退化为整租户失效
     * （默认实现就是这个语义，保证老实现不改也能编译与工作）。
     *
     * @param tenantId 租户
     * @param faqId    FAQ 主键；为 null 时等价于整租户失效
     */
    default void invalidate(Long tenantId, Long faqId) {
        invalidate(tenantId);
    }
}
