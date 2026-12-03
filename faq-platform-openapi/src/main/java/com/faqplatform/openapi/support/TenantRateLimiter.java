package com.faqplatform.openapi.support;

/**
 * 租户级限流器。单实例用进程内实现；多实例替换为 Redis 实现，接口不变。
 */
public interface TenantRateLimiter {

    /**
     * 尝试获取一个许可。
     *
     * @param key             限流维度，形如 {@code tenantId:appId}
     * @param permitsPerSecond 每秒许可数，小于等于 0 表示不限流
     * @return true 放行，false 超限
     */
    boolean tryAcquire(String key, int permitsPerSecond);
}
