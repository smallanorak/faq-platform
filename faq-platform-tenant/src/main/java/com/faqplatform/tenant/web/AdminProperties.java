package com.faqplatform.tenant.web;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.util.List;
import java.util.Optional;

/**
 * 管理端鉴权配置。
 * <p>管理端身份只认令牌，令牌绑定租户；请求头中的 X-Tenant-Id 不再作为身份来源。
 * 生产环境应替换为 OAuth2 / OIDC / 网关透传，本配置为单机与内网的最小可用形态。</p>
 *
 * @param enabled           是否启用管理端鉴权（关闭仅供本地调试，会打印告警）
 * @param tokenHeader       令牌请求头
 * @param tokens            令牌与租户的绑定关系
 * @param rejectTenantHeader 客户端显式传入租户头且与令牌不一致时是否直接拒绝
 */
@ConfigurationProperties(prefix = "faq.admin")
public record AdminProperties(
        @DefaultValue("true") boolean enabled,
        @DefaultValue("X-Admin-Token") String tokenHeader,
        @DefaultValue List<AdminToken> tokens,
        @DefaultValue("true") boolean rejectTenantHeader) {

    public Optional<AdminToken> find(String rawToken) {
        if (rawToken == null) {
            return Optional.empty();
        }
        String trimmed = rawToken.trim();
        return tokens.stream().filter(token -> token.token().equals(trimmed)).findFirst();
    }

    /**
     * @param token    令牌明文（生产环境由密钥管理注入）
     * @param tenantId 绑定的租户
     * @param role     角色：TENANT_ADMIN（读写）/ READONLY（只允许 GET）
     * @param name     令牌名，写入审计 operator；缺省回落 admin
     */
    public record AdminToken(String token, Long tenantId, String role, String name) {

        /** 审计里的操作人标识。 */
        public String displayName() {
            return name == null || name.isBlank() ? "admin" : name.trim();
        }

        /** 只读角色：非 GET/HEAD 请求一律拒绝。 */
        public boolean readonly() {
            return "READONLY".equalsIgnoreCase(role);
        }
    }
}
