package com.faqplatform.core.spi;

/**
 * 所有插件的公共契约。插件通过 Spring Bean 注册，由 {@code PluginRegistry} 统一发现。
 */
public interface FaqPlugin {

    /** 插件唯一标识，如 memory / es / ollama，用于租户配置与日志定位。 */
    String name();

    /** 排序值，越小越优先，用于同类插件择一。 */
    default int order() {
        return 100;
    }

    /** 是否启用，运行期可按租户或开关动态判断。 */
    default boolean enabled() {
        return true;
    }
}
