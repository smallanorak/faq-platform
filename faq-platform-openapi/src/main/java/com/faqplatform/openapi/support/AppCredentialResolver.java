package com.faqplatform.openapi.support;

import com.faqplatform.openapi.config.OpenApiProperties;

import java.util.Optional;

/**
 * 应用凭据解析入口：签名过滤器只依赖这个接口，不关心凭据来自配置文件还是数据库。
 *
 * <p>拆出接口的原因：V7 之前凭据只有配置一个来源，过滤器直接读 {@code OpenApiProperties} 即可；
 * 凭据入库后需要"表优先、配置兜底"，把来源选择收进实现，过滤器改一行构造参数就能切换，
 * 也便于单测里塞假实现。</p>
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
