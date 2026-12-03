package com.faqplatform.tenant.web;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * 租户上下文请求头配置。
 *
 * @param tenantHeader 租户标识请求头
 * @param appHeader    应用标识请求头
 * @param traceHeader  链路标识请求头
 */
@ConfigurationProperties(prefix = "faq.tenant")
public record TenantProperties(
        @DefaultValue("X-Tenant-Id") String tenantHeader,
        @DefaultValue("X-App-Id") String appHeader,
        @DefaultValue("X-Trace-Id") String traceHeader) {
}
