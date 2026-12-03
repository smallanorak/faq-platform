package com.faqplatform.openapi.support;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 进程内 nonce 存储：适合单实例 / 演示环境。
 * <p>多实例部署必须替换为 Redis 等共享存储，否则防重放只在单节点有效。</p>
 */
public class InMemoryNonceStore implements NonceStore {

    private static final int CLEAN_THRESHOLD = 10_000;

    private final Map<String, Instant> store = new ConcurrentHashMap<>();
    private final AtomicInteger counter = new AtomicInteger();

    @Override
    public boolean tryConsume(String key, Duration ttl) {
        Instant now = Instant.now();
        evictIfNecessary(now);
        Instant expireAt = now.plus(ttl);
        Instant previous = store.putIfAbsent(key, expireAt);
        if (previous == null) {
            return true;
        }
        if (previous.isBefore(now)) {
            // 已过期，覆盖占用
            return store.replace(key, previous, expireAt);
        }
        return false;
    }

    private void evictIfNecessary(Instant now) {
        if (counter.incrementAndGet() % 1000 != 0) {
            return;
        }
        store.entrySet().removeIf(entry -> entry.getValue().isBefore(now));
        if (store.size() > CLEAN_THRESHOLD) {
            store.clear();
        }
    }
}
