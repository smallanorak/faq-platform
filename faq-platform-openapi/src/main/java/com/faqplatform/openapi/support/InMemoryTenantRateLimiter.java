package com.faqplatform.openapi.support;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 进程内固定窗口限流：每秒一个窗口，实现简单可预期。
 * <p>窗口切换的瞬时突刺最多为 2 倍配额，对问答接口可接受；需要严格平滑时换令牌桶或 Redis。</p>
 */
public class InMemoryTenantRateLimiter implements TenantRateLimiter {

    private static final long WINDOW_MILLIS = 1000L;

    private static final int CLEAN_INTERVAL = 1000;

    private final Map<String, Window> windows = new ConcurrentHashMap<>();
    private final AtomicInteger tick = new AtomicInteger();

    @Override
    public boolean tryAcquire(String key, int permitsPerSecond) {
        if (permitsPerSecond <= 0) {
            return true;
        }
        evictIfNecessary();
        return windows.computeIfAbsent(key, ignored -> new Window()).tryAcquire(permitsPerSecond);
    }

    private void evictIfNecessary() {
        if (tick.incrementAndGet() % CLEAN_INTERVAL != 0) {
            return;
        }
        long now = System.currentTimeMillis();
        windows.entrySet().removeIf(entry -> now - entry.getValue().windowStart() > WINDOW_MILLIS * 60);
    }

    private static final class Window {

        private long windowStart = System.currentTimeMillis();
        private int count;

        synchronized boolean tryAcquire(int limit) {
            long now = System.currentTimeMillis();
            if (now - windowStart >= WINDOW_MILLIS) {
                windowStart = now;
                count = 0;
            }
            if (count >= limit) {
                return false;
            }
            count++;
            return true;
        }

        synchronized long windowStart() {
            return windowStart;
        }
    }
}
