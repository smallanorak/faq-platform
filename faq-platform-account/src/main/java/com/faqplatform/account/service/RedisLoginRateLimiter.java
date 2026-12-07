package com.faqplatform.account.service;

import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.data.redis.connection.RedisConnection;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;

/**
 * Redis 版登录限流：固定分钟窗口，INCR + 首次 EXPIRE 原子执行。
 *
 * <p>多实例部署时计数共享，避免攻击者在实例间轮换绕过。Redis 不可用时启动失败，
 * 运行期异常按拒绝处理，不能静默退化成不限流。</p>
 */
public class RedisLoginRateLimiter implements LoginRateLimitStore, InitializingBean {

    private static final Logger log = LoggerFactory.getLogger(RedisLoginRateLimiter.class);

    private static final String KEY_PREFIX = "faq:login:ip:";

    private static final DefaultRedisScript<Long> INCR_SCRIPT = new DefaultRedisScript<>(
            "local c = redis.call('INCR', KEYS[1]) "
                    + "if c == 1 then redis.call('EXPIRE', KEYS[1], ARGV[1]) end "
                    + "return c",
            Long.class);

    private final StringRedisTemplate redisTemplate;
    private final int limitPerMinute;

    public RedisLoginRateLimiter(StringRedisTemplate redisTemplate, int limitPerMinute) {
        this.redisTemplate = redisTemplate;
        this.limitPerMinute = Math.max(1, limitPerMinute);
    }

    @Override
    public void afterPropertiesSet() {
        try (RedisConnection connection = redisTemplate.getConnectionFactory().getConnection()) {
            connection.ping();
        } catch (RuntimeException ex) {
            throw new IllegalStateException("faq.console.login-rate-limit-store=redis，但 Redis 不可用；拒绝启动避免登录限流失效", ex);
        }
        log.info("登录限流使用 Redis 共享计数，单 IP 每分钟上限 {}", limitPerMinute);
    }

    @Override
    public boolean tryAcquire(String ip) {
        String key = KEY_PREFIX + keyPart(ip) + ":" + (System.currentTimeMillis() / 60_000L);
        try {
            Long count = redisTemplate.execute(INCR_SCRIPT, List.of(key), "70");
            return count != null && count <= limitPerMinute;
        } catch (RuntimeException ex) {
            log.warn("登录限流 Redis 计数失败，按拒绝处理：{}", ex.getMessage());
            return false;
        }
    }

    private static String keyPart(String ip) {
        return ip == null || ip.isBlank() ? "unknown" : ip;
    }
}
