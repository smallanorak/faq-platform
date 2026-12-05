package com.faqplatform.core.spi;

/**
 * 租户级系统提示词的读写入口。
 *
 * <p>插件不内置业务提示词：全局默认值放在插件配置里，租户需要不同的口径
 * （称呼、业务边界、话术要求）时由本接口提供，Pipeline 在每次生成前取一次。
 * 未装配实现时一律使用插件默认值，Lite 模式不受影响。</p>
 */
public interface SystemPromptStore {

    /**
     * 取租户自定义提示词。
     *
     * @return 提示词原文；租户未配置或已清空时返回 null，由插件回落默认值
     */
    String promptFor(Long tenantId);

    /**
     * 保存租户提示词并让本机缓存立即失效。
     *
     * @param prompt 提示词；空白表示清除，回落插件默认值
     */
    void save(Long tenantId, String prompt);
}
