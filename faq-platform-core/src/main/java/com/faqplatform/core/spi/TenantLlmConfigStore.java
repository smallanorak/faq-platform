package com.faqplatform.core.spi;

import java.util.Optional;

/**
 * 租户级模型配置读取口：生成插件按 {@code tenantId} 取覆盖项，取不到就走平台默认配置。
 *
 * <p>放在 core 只定义读契约，存储在 {@code faq-platform-tenant}；插件模块不直接依赖租户模块，
 * 未装配实现时生成仍按全局配置工作。</p>
 */
public interface TenantLlmConfigStore {

    /**
     * @param tenantId 租户 ID，可为 null（匿名调用一律走平台默认）
     * @return 该租户启用的自有模型；没有或未启用时为空
     */
    Optional<LlmOverride> findOverride(Long tenantId);

    /**
     * @param baseUrl OpenAI 兼容的版本段地址，例如 {@code https://api.deepseek.com/v1}
     * @param model   模型名
     * @param apiKey  明文 Key（仅内存传递，不落日志）
     */
    record LlmOverride(String baseUrl, String model, String apiKey) {}
}
