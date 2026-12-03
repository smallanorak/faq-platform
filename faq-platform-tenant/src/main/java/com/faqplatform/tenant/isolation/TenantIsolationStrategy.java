package com.faqplatform.tenant.isolation;

/**
 * 租户隔离策略。默认行级隔离（共享库 + tenant_id），后续可扩展独立 schema / 独立库。
 */
public interface TenantIsolationStrategy {

    /** 策略标识：row / schema / database。 */
    String name();

    /** 缓存 key 前缀，保证不同租户的缓存互不可见。 */
    String cacheKey(Long tenantId, String key);

    /** 检索引擎索引名（ES 索引 / 向量集合）。 */
    String indexName(Long tenantId, String base);
}
