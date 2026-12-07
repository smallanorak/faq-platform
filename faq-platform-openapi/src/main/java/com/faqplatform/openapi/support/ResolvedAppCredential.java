package com.faqplatform.openapi.support;

import com.faqplatform.core.net.IpPolicy;
import com.faqplatform.openapi.config.OpenApiProperties;

/**
 * 开放接口运行时凭据：签名密钥、归属租户、QPS 与 IP 策略同一份缓存。
 *
 * <p>IP 策略与凭据同生命周期，避免每个请求第二次查库，也避免“凭据已命中但策略读取失败”
 * 时出现策略状态不确定。</p>
 */
public record ResolvedAppCredential(String appId, String appSecret, Long tenantId, int maxQps, IpPolicy ipPolicy) {

    public static ResolvedAppCredential fromConfig(OpenApiProperties.AppCredential app) {
        IpPolicy policy = IpPolicy.of(app.ipPolicyMode(), app.allowedCidrs());
        if (policy.mode() != IpPolicy.Mode.OFF && !policy.hasRules()) {
            throw new IllegalArgumentException("开放接口配置应用 " + app.appId() + " 启用了 IP 策略但没有 allowed-cidrs");
        }
        return new ResolvedAppCredential(app.appId(), app.appSecret(), app.tenantId(), app.maxQps(), policy);
    }
}
