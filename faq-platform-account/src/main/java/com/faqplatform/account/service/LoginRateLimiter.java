package com.faqplatform.account.service;

import java.time.Clock;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 登录接口的按 IP 分钟级限流：防同一来源换号撞库。
 *
 * <p>单机内存窗口，只在开发和单实例使用；prod 或集群模式由
 * {@link RedisLoginRateLimiter} 共享计数，避免在实例间轮换绕过。</p>
 */
public class LoginRateLimiter implements LoginRateLimitStore {

    private static final int MAX_ENTRIES = 100_000;

    private final int limitPerMinute;
    private final Clock clock;
    private final ConcurrentHashMap<String, Window> windows = new ConcurrentHashMap<>();

    public LoginRateLimiter(int limitPerMinute) {
        this(limitPerMinute, Clock.systemUTC());
    }

    LoginRateLimiter(int limitPerMinute, Clock clock) {
        this.limitPerMinute = Math.max(1, limitPerMinute);
        this.clock = clock;
    }

    /** @return true 表示本次请求放行，false 表示本分钟已超限 */
    @Override
    public boolean tryAcquire(String ip) {
        if (windows.size() > MAX_ENTRIES) {
            windows.clear();
        }
        long minute = clock.millis() / 60_000L;
        Window window = windows.compute(
                key(ip),
                (k, old) -> old == null || old.minute() != minute
                        ? new Window(minute, 1)
                        : new Window(minute, old.count() + 1));
        return window.count() <= limitPerMinute;
    }

    private static String key(String ip) {
        return ip == null || ip.isBlank() ? "unknown" : ip;
    }

    private record Window(long minute, int count) {}
}
