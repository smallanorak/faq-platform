package com.faqplatform.account.service;

import com.faqplatform.core.web.LoginAttemptLimiter;

/**
 * 登录按来源 IP 的分钟级限流。单实例用内存实现，多实例强制 Redis，避免每台各算一份。
 */
public interface LoginRateLimitStore extends LoginAttemptLimiter {

    /** @return true 表示本次请求放行，false 表示本分钟已超限 */
    @Override
    boolean tryAcquire(String key);
}
