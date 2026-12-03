package com.faqplatform.tenant.isolation;

/**
 * 行级隔离：各租户共享表结构与检索引擎，通过 tenant_id 过滤。
 * <p>索引与缓存仍按租户物理隔离，避免查询条件遗漏导致串租户。</p>
 */
public class RowIsolationStrategy implements TenantIsolationStrategy {

    @Override
    public String name() {
        return "row";
    }

    @Override
    public String cacheKey(Long tenantId, String key) {
        return "faq:" + tenantId + ":" + key;
    }

    @Override
    public String indexName(Long tenantId, String base) {
        return "faq_" + base + "_" + tenantId;
    }
}
