package com.faqplatform.core.exception;

/**
 * 插件执行异常。Pipeline 捕获后按配置决定降级还是继续抛出。
 */
public class PluginException extends RuntimeException {

    private final String pluginName;

    public PluginException(String pluginName, String message, Throwable cause) {
        super(message, cause);
        this.pluginName = pluginName;
    }

    public String pluginName() {
        return pluginName;
    }
}
