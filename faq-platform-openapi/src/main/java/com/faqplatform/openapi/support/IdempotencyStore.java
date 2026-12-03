package com.faqplatform.openapi.support;

import java.time.Duration;
import java.util.Optional;

/**
 * 开放接口幂等存储。
 *
 * <p>语义是"占位 → 处理 → 回填结果"：先 {@link #tryLock} 抢到占位才处理，
 * 处理完用 {@link #complete} 写入结果；抢不到时用 {@link #result} 判断是"处理中"还是"已完成"。
 * 处理失败要 {@link #release} 把占位删掉，否则客户端拿同一个键重试会一直撞处理中。</p>
 */
public interface IdempotencyStore {

    /** 抢占幂等键；首次返回 true，已存在（处理中或已完成）返回 false。 */
    boolean tryLock(String key, Duration ttl);

    /** 读取已完成的结果；处理中、不存在或已过期返回 empty。 */
    Optional<String> result(String key);

    /** 回填最终结果并重置过期时间。 */
    void complete(String key, String value, Duration ttl);

    /** 释放占位（只对未完成的键生效），用于处理失败后允许客户端重试。 */
    void release(String key);
}
