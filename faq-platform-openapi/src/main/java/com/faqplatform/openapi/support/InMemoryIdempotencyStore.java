package com.faqplatform.openapi.support;

import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 进程内幂等存储：单实例 / 演示环境。
 * <p>多实例部署必须换 {@link RedisIdempotencyStore}，否则同一个键打到不同节点会各算各的。</p>
 */
public class InMemoryIdempotencyStore implements IdempotencyStore {

    private static final int CLEAN_THRESHOLD = 10_000;

    private record Entry(String value, boolean done, Instant expireAt) {}

    private final Map<String, Entry> store = new ConcurrentHashMap<>();
    private final AtomicInteger counter = new AtomicInteger();

    @Override
    public boolean tryLock(String key, Duration ttl) {
        Instant now = Instant.now();
        evictIfNecessary(now);
        Entry fresh = new Entry("", false, now.plus(ttl));
        Entry previous = store.putIfAbsent(key, fresh);
        if (previous == null) {
            return true;
        }
        if (previous.expireAt().isBefore(now)) {
            return store.replace(key, previous, fresh);
        }
        return false;
    }

    @Override
    public Optional<String> result(String key) {
        Entry entry = store.get(key);
        if (entry == null || !entry.done() || entry.expireAt().isBefore(Instant.now())) {
            return Optional.empty();
        }
        return Optional.of(entry.value());
    }

    @Override
    public void complete(String key, String value, Duration ttl) {
        store.put(key, new Entry(value, true, Instant.now().plus(ttl)));
    }

    @Override
    public void release(String key) {
        store.computeIfPresent(key, (k, entry) -> entry.done() ? entry : null);
    }

    private void evictIfNecessary(Instant now) {
        if (counter.incrementAndGet() % 1000 != 0) {
            return;
        }
        store.entrySet().removeIf(entry -> entry.getValue().expireAt().isBefore(now));
        int overflow = store.size() - CLEAN_THRESHOLD;
        if (overflow <= 0) {
            return;
        }
        // 超限时按「已完成优先、最早过期优先」淘汰一批，绝不整表清空：
        // clear() 会连同进行中（done=false）的锁一起丢掉，让同键请求被重复处理，
        // 等于在最需要幂等的时刻把幂等关掉。
        List<String> victims = store.entrySet().stream()
                .sorted(Comparator.comparing(
                                (Map.Entry<String, Entry> e) -> !e.getValue().done())
                        .thenComparing(e -> e.getValue().expireAt()))
                .limit(overflow)
                .map(Map.Entry::getKey)
                .toList();
        victims.forEach(store::remove);
    }
}
