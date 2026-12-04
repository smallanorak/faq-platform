package com.faqplatform.core.spi;

/**
 * 租户级兜底话术解析。
 * <p>Pipeline 在走 FALLBACK 分支时先问这里要一段租户自定义文案，
 * 返回 null 或空串表示没有自定义，由编排器回落到全局配置 {@code faq.pipeline.fallback-answer}。</p>
 * <p>实现方必须只按传入的 tenantId 取数，不允许跨租户兜底。</p>
 */
public interface FallbackPhraseResolver {

    /** 返回该租户启用中的兜底话术；没有则返回 null。 */
    String resolveFallback(long tenantId);
}
