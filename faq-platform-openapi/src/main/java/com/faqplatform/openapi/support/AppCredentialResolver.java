package com.faqplatform.openapi.support;

import com.faqplatform.openapi.config.OpenApiProperties;

import java.util.Optional;

/**
 * 应用凭据解析入口：签名过滤器只依赖这个接口，不关心凭据来自配置文件还是数据库。
 *
 * <p>凭据有两类来源：数据库表与配置文件，表优先、配置兜底。来源选择收在实现里，
 * 过滤器只注入接口，单测可替换为假实现。</p>
 */
public interface AppCredentialResolver {

    /**
     * 按 appId 解析凭据。
     *
     * @param appId 请求头里的应用标识
     * @return 可用凭据；不存在、已停用、密钥不可解密时返回 empty（调用方统一按鉴权失败处理，不区分原因）
     */
    Optional<OpenApiProperties.AppCredential> resolve(String appId);
}
