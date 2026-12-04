package com.faqplatform.openapi.support;

import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 进程内幂等存储的行为约定：占位互斥、结果回放、失败可重试、过期可重新占位。
 */
class IdempotencyStoreTest {

    private static final Duration TTL = Duration.ofMinutes(10);

    private final InMemoryIdempotencyStore store = new InMemoryIdempotencyStore();

    @Test
    void secondLockIsRejectedWhileInProgress() {
        assertThat(store.tryLock("demo-app:abc", TTL)).isTrue();
        assertThat(store.tryLock("demo-app:abc", TTL)).isFalse();
        assertThat(store.result("demo-app:abc")).isEmpty();
    }

    @Test
    void completedResultIsReplayed() {
        store.tryLock("demo-app:abc", TTL);
        store.complete("demo-app:abc", "{\"answer\":\"ok\"}", TTL);
        assertThat(store.result("demo-app:abc")).contains("{\"answer\":\"ok\"}");
        // 已完成仍然占着键，但结果可以读出来
        assertThat(store.tryLock("demo-app:abc", TTL)).isFalse();
    }

    @Test
    void releaseOnFailureAllowsRetry() {
        store.tryLock("demo-app:abc", TTL);
        store.release("demo-app:abc");
        assertThat(store.tryLock("demo-app:abc", TTL)).isTrue();
    }

    @Test
    void releaseDoesNotDropCompletedResult() {
        store.tryLock("demo-app:abc", TTL);
        store.complete("demo-app:abc", "done", TTL);
        store.release("demo-app:abc");
        assertThat(store.result("demo-app:abc")).contains("done");
    }

    @Test
    void expiredLockCanBeAcquiredAgain() throws InterruptedException {
        assertThat(store.tryLock("demo-app:abc", Duration.ofMillis(20))).isTrue();
        Thread.sleep(50);
        assertThat(store.result("demo-app:abc")).isEmpty();
        assertThat(store.tryLock("demo-app:abc", TTL)).isTrue();
    }

    @Test
    void keysAreIsolated() {
        store.tryLock("demo-app:a", TTL);
        assertThat(store.tryLock("demo-app:b", TTL)).isTrue();
        assertThat(store.tryLock("other-app:a", TTL)).isTrue();
    }

    @Test
    void overflowEvictsOldestInsteadOfDroppingEverything() {
        // 灌满到阈值以上，再放入一条「最新」的：淘汰只能发生在最旧的一端
        for (int i = 0; i < 10_000; i++) {
            store.complete("bulk-" + i, "OK", TTL);
        }
        store.complete("keep-me", "OK", TTL);
        for (int i = 0; i < 1_000; i++) {
            store.tryLock("probe-" + i, TTL);   // 累计到 1000 次写入时触发一次清理
        }
        assertThat(store.tryLock("keep-me", TTL))
                .as("清理不应清空整表，最新条目必须还在")
                .isFalse();
        assertThat(store.tryLock("bulk-0", TTL))
                .as("最旧的条目应被淘汰")
                .isTrue();
    }
}
