package com.faqplatform.openapi.support;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.data.redis.core.script.RedisScript;

/**
 * Redis 共享实现的行为约定：不需要真实 Redis，用 Mock 校验调用语义与边界判定。
 */
class RedisSharedStateTest {

    @Test
    @SuppressWarnings("unchecked")
    void nonceUsesSetIfAbsentWithTtl() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        ValueOperations<String, String> ops = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(ops);
        when(ops.setIfAbsent(anyString(), anyString(), any(Duration.class))).thenReturn(true, false);

        RedisNonceStore store = new RedisNonceStore(redis);

        assertTrue(store.tryConsume("app:nonce-1", Duration.ofMinutes(5)), "首次占位成功");
        assertFalse(store.tryConsume("app:nonce-1", Duration.ofMinutes(5)), "重复 nonce 必须拒绝");
    }

    @Test
    void rateLimiterAllowsUpToQuota() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        when(redis.execute(any(RedisScript.class), anyList(), any(Object[].class)))
                .thenReturn(1L, 2L, 3L, 4L);

        RedisTenantRateLimiter limiter = new RedisTenantRateLimiter(redis);

        assertTrue(limiter.tryAcquire("1:demo-app", 3));
        assertTrue(limiter.tryAcquire("1:demo-app", 3));
        assertTrue(limiter.tryAcquire("1:demo-app", 3));
        assertFalse(limiter.tryAcquire("1:demo-app", 3), "第 4 次超过配额必须拒绝");
    }

    @Test
    void rateLimiterFailsClosedWhenRedisReturnsNull() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        when(redis.execute(any(RedisScript.class), anyList(), any(Object[].class)))
                .thenReturn(null);

        assertFalse(new RedisTenantRateLimiter(redis).tryAcquire("1:demo-app", 10), "Redis 异常时按拒绝处理，避免打穿后端");
    }

    @Test
    void zeroQuotaMeansUnlimited() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        RedisTenantRateLimiter limiter = new RedisTenantRateLimiter(redis);

        assertTrue(limiter.tryAcquire("1:demo-app", 0), "配额 0 表示不限流，不应访问 Redis");
    }

    @Test
    void nonceKeyIsNamespaced() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        ValueOperations<String, String> ops = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(ops);
        when(ops.setIfAbsent(eq("faq:nonce:app:nonce-9"), eq("1"), any(Duration.class)))
                .thenReturn(true);

        assertTrue(
                new RedisNonceStore(redis).tryConsume("app:nonce-9", Duration.ofMinutes(1)),
                "nonce key 必须带 faq:nonce: 前缀，避免与业务 key 冲突");
    }
}
