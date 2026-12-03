package com.faqplatform.core.context;

/**
 * 当前请求的租户信息。
 *
 * @param tenantId 租户 ID
 * @param appId    接入应用标识（业务 appId），管理端请求可为空
 * @param traceId  链路 ID
 * @param locale   语言区域，如 zh-CN
 */
public record TenantInfo(Long tenantId, String appId, String traceId, String locale) {
}
