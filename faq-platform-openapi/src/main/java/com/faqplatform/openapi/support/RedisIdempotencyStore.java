package com.faqplatform.openapi.support;

import org.springframework.data.redis.core.StringRedisTemplate;

import java.time.Duration;
import java.util.Optional;

/**
 * 基于 Redis 的幂等存储：`SET key PROCESSING NX EX ttl` 抢位，处理完覆盖成结果。
 * <p>多实例部署用它，保证同一个 Idempotency-Key 在任意节点都只会被真正处理一次。</p>
 * <p>Redis 不可用时异常直接抛给调用方——幂等降级成"每次都处理"没有意义，宁可返回错误。</p>
 */
public class RedisIdempotencyStore implements IdempotencyStore {

    private static final String KEY_PREFIX = "faq:idem:";

    private static final String PROCESSING = "__PROCESSING__";

    private final StringRedisTemplate redisTemplate;

    public RedisIdempotencyStore(StringRedisTemplate redisTemplate) {
        this.redisTemplate = redisTemplate;
    }

    @Override
    public boolean tryLock(String key, Duration ttl) {
        Boolean acquired = redisTemplate.opsForValue().setIfAbsent(KEY_PREFIX + key, PROCESSING, ttl);
        return Boolean.TRUE.equals(acquired);
    }

    @Override
    public Optional<String> result(String key) {
        String value = redisTemplate.opsForValue().get(KEY_PREFIX + key);
        if (value == null || PROCESSING.equals(value)) {
            return Optional.empty();
        }
        return Optional.of(value);
    }

    @Override
    public void complete(String key, String value, Duration ttl) {
        redisTemplate.opsForValue().set(KEY_PREFIX + key, value, ttl);
    }

    @Override
    public void release(String key) {
        // 只删仍在处理中的占位，别把已经回填的结果误删了
        String value = redisTemplate.opsForValue().get(KEY_PREFIX + key);
        if (PROCESSING.equals(value)) {
            redisTemplate.delete(KEY_PREFIX + key);
        }
    }
}
