package com.faqplatform.tenant.web;

import java.util.Optional;

/**
 * 管理端令牌解析：把请求头里的明文令牌换成「绑定了租户的身份」。
 *
 * <p>抽成接口是为了让 {@code AdminAuthFilter} 不关心令牌来自 yml 还是 admin_token 表，
 * 也便于测试直接注入固定返回值。</p>
 */
@FunctionalInterface
public interface AdminTokenResolver {

    /**
     * @param rawToken 请求头里的原始令牌
     * @return 命中的令牌身份；空表示无效
     */
    Optional<AdminProperties.AdminToken> find(String rawToken);
}
