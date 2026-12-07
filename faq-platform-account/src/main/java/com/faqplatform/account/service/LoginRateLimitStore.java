package com.faqplatform.account.service;

/**
 * 登录按来源 IP 的分钟级限流。单实例用内存实现，多实例强制 Redis，避免每台各算一份。
 */
public interface LoginRateLimitStore {

    /** @return true 表示本次请求放行，false 表示本分钟已超限 */
    boolean tryAcquire(String ip);
}
