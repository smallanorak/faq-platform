package com.faqplatform.openapi.support;

import java.time.Duration;

/**
 * nonce 去重存储。单实例用进程内实现；多实例部署替换为 Redis 实现（实现本接口即可）。
 */
public interface NonceStore {

    /**
     * 尝试占用一个 nonce。首次占用返回 true，重复返回 false。
     */
    boolean tryConsume(String key, Duration ttl);
}
