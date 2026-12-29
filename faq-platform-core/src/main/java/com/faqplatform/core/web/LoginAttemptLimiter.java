package com.faqplatform.core.web;

/**
 * 登录尝试限流抽象：按任意维度（来源 IP、账号+IP 等）做分钟级窗口计数。
 *
 * <p>放在 core 是为了让各业务模块（账号登录、管理台登录等）都能复用同一套限流实现，
 * 而不引入模块间循环依赖：单实例用内存实现，多实例（prod/cluster）强制 Redis 共享计数。</p>
 */
public interface LoginAttemptLimiter {

    /** @return true 表示本次尝试放行，false 表示本分钟已超限 */
    boolean tryAcquire(String key);
}