package com.faqplatform.openapi.support;

import org.springframework.data.redis.core.StringRedisTemplate;

import java.time.Duration;

/**
 * 基于 Redis 的 nonce 存储：`SET key 1 NX EX ttl` 原子占位。
 * <p>多实例部署必须使用本实现，否则同一 nonce 在 A 节点用过仍可在 B 节点重放。</p>
 * <p>Redis 不可用时抛异常由调用方按 503 处理——防重放失效时必须拒绝放行，不能降级为放行。</p>
 */
public class RedisNonceStore implements NonceStore {

    private static final String KEY_PREFIX = "faq:nonce:";

    private final StringRedisTemplate redisTemplate;

    public RedisNonceStore(StringRedisTemplate redisTemplate) {
        this.redisTemplate = redisTemplate;
    }

    @Override
    public boolean tryConsume(String key, Duration ttl) {
        Boolean acquired = redisTemplate.opsForValue().setIfAbsent(KEY_PREFIX + key, "1", ttl);
        return Boolean.TRUE.equals(acquired);
    }
}
