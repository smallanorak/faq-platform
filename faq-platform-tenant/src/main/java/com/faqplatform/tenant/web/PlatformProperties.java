package com.faqplatform.tenant.web;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.util.List;
import java.util.Optional;

/**
 * 平台端鉴权配置（跨租户治理）。
 * <p>平台令牌与租户令牌是两套独立凭据：平台令牌只作用于 {@code /api/v1/platform/**}，
 * 且不绑定租户（治理本身就要跨租户）。生产环境必须用环境变量覆盖默认令牌。</p>
 *
 * @param tokenHeader 平台令牌请求头
 * @param tokens      平台令牌列表
 */
@ConfigurationProperties(prefix = "faq.platform")
public record PlatformProperties(
        @DefaultValue("X-Platform-Token") String tokenHeader,
        @DefaultValue List<PlatformToken> tokens) {

    public Optional<PlatformToken> find(String rawToken) {
        if (rawToken == null) {
            return Optional.empty();
        }
        String trimmed = rawToken.trim();
        return tokens.stream().filter(token -> token.token().equals(trimmed)).findFirst();
    }

    /**
     * @param token 令牌明文（生产环境由密钥管理注入）
     * @param name  令牌名，写入日志便于定位
     */
    public record PlatformToken(String token, String name) {

        public String displayName() {
            return name == null || name.isBlank() ? "platform" : name.trim();
        }
    }
}
