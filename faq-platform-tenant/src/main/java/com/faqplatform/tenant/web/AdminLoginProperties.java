package com.faqplatform.tenant.web;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * 管理台账号密码登录配置。
 *
 * <p>部署形态里管理台以往要求手填管理端令牌（{@code X-Admin-Token}），
 * 对内部使用者并不友好：令牌是运维物，记不住、也不好轮换。这里补一层账号密码入口，
 * 校验通过后由后端签发一枚绑定租户的管理端令牌，前端只保管这枚短期令牌，用户全程看不到它。</p>
 *
 * <p>令牌本身仍走 {@code admin_token} 表，所以吊销、审计、多实例缓存失效都与原机制一致；
 * 本类只负责「谁能换到令牌」。</p>
 *
 * @param enabled       是否启用账号密码登录
 * @param username      登录用户名
 * @param password      登录密码（建议由环境变量注入，不进配置文件）
 * @param tenantId      登录后签发令牌绑定的租户
 * @param role          登录后签发令牌的角色：TENANT_ADMIN / READONLY
 * @param platformToken 可选：同时下发的平台治理令牌，登录后前端自动带上，不再手填
 */
@ConfigurationProperties(prefix = "faq.admin-login")
public record AdminLoginProperties(
        @DefaultValue("true") boolean enabled,
        @DefaultValue("admin") String username,
        @DefaultValue("") String password,
        @DefaultValue("1") Long tenantId,
        @DefaultValue("TENANT_ADMIN") String role,
        @DefaultValue("") String platformToken) {

    /** 配置缺失时视为未开放，避免空密码就能登录。 */
    public boolean usable() {
        return enabled && username != null && !username.isBlank() && password != null && !password.isBlank();
    }
}
