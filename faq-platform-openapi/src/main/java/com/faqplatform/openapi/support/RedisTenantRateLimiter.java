package com.faqplatform.openapi.support;

import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;

import java.util.List;

/**
 * 基于 Redis 的固定窗口限流：key 带秒级窗口，INCR + 首次 PEXPIRE 原子完成。
 * <p>相比进程内实现，多实例共享同一计数，配额是「整集群每秒」而不是「每实例每秒」。</p>
 */
public class RedisTenantRateLimiter implements TenantRateLimiter {

    /** 窗口 1 秒；多给 1 秒过期余量，避免边界时刻 key 提前消失导致窗口内计数被重置。 */
    private static final long WINDOW_MILLIS = 2000L;

    private static final String KEY_PREFIX = "faq:rate:";

    private static final DefaultRedisScript<Long> INCR_SCRIPT = new DefaultRedisScript<>(
            "local c = redis.call('INCR', KEYS[1]) "
                    + "if c == 1 then redis.call('PEXPIRE', KEYS[1], ARGV[1]) end "
                    + "return c",
            Long.class);

    private final StringRedisTemplate redisTemplate;

    public RedisTenantRateLimiter(StringRedisTemplate redisTemplate) {
        this.redisTemplate = redisTemplate;
    }

    @Override
    public boolean tryAcquire(String key, int permitsPerSecond) {
        if (permitsPerSecond <= 0) {
            return true;
        }
        String windowKey = KEY_PREFIX + key + ":" + (System.currentTimeMillis() / 1000);
        Long count = redisTemplate.execute(INCR_SCRIPT, List.of(windowKey),
                String.valueOf(WINDOW_MILLIS));
        if (count == null) {
            // 脚本执行异常（连接断开等）：限流失效时按拒绝处理，避免打穿后端
            return false;
        }
        return count <= permitsPerSecond;
    }
}
