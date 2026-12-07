package com.faqplatform.account.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.RedisConnection;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;

class RedisLoginRateLimiterTest {

    @Test
    void startupFailsWhenRedisUnavailable() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        RedisConnectionFactory factory = mock(RedisConnectionFactory.class);
        RedisConnection connection = mock(RedisConnection.class);
        when(redis.getConnectionFactory()).thenReturn(factory);
        when(factory.getConnection()).thenReturn(connection);
        when(connection.ping()).thenThrow(new IllegalStateException("connection refused"));

        RedisLoginRateLimiter limiter = new RedisLoginRateLimiter(redis, 5);

        assertThatThrownBy(limiter::afterPropertiesSet)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Redis 不可用");
    }

    @Test
    void acquireAllowsUntilLimitThenRejects() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        when(redis.execute(any(RedisScript.class), anyList(), any())).thenReturn(5L, 6L);

        RedisLoginRateLimiter limiter = new RedisLoginRateLimiter(redis, 5);

        assertThat(limiter.tryAcquire("1.2.3.4")).isTrue();
        assertThat(limiter.tryAcquire("1.2.3.4")).isFalse();
    }

    @Test
    void runtimeFailureFailsClosed() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        when(redis.execute(any(RedisScript.class), anyList(), any())).thenThrow(new IllegalStateException("timeout"));

        RedisLoginRateLimiter limiter = new RedisLoginRateLimiter(redis, 5);

        assertThat(limiter.tryAcquire("1.2.3.4")).isFalse();
    }

    @Test
    void blankIpUsesUnknownKey() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        when(redis.execute(any(RedisScript.class), anyList(), any())).thenReturn(1L);

        RedisLoginRateLimiter limiter = new RedisLoginRateLimiter(redis, 5);

        assertThat(limiter.tryAcquire(" ")).isTrue();
    }
}
