package com.faqplatform.billing.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * 计费与支付配置。商户号/密钥/证书不放这里，统一在 {@code payment_channel_config} 表里维护，
 * 这里只保留总开关、订单有效期与线下对公信息。
 *
 * @param enabled    计费模块总开关；关闭后门户的套餐/账单接口返回 404
 * @param orderTtl   订单有效期，超时后前端应重新下单
 * @param payBaseUrl 沙箱收银台地址前缀（Mock 通道用），同源部署填空串即可
 * @param mockEnabled 是否开放 Mock 通道；默认关闭，仅开发 profile 显式开启
 * @param paymentEnv  支付环境：SANDBOX/PROD，用于渠道配置自检与门户展示
 * @param manual     线下对公信息，充值/续费选 MANUAL 时展示
 */
@ConfigurationProperties(prefix = "faq.billing")
public record BillingProperties(
        @DefaultValue("true") boolean enabled,
        @DefaultValue("2h") Duration orderTtl,
        @DefaultValue("") String payBaseUrl,
        @DefaultValue("false") boolean mockEnabled,
        @DefaultValue("SANDBOX") String paymentEnv,
        @DefaultValue Manual manual) {

    /**
     * @param bankName    开户行
     * @param accountName 户名
     * @param accountNo   账号
     * @param remark      附言要求（例如「请填订单号后 6 位」）
     */
    public record Manual(
            @DefaultValue("示例银行青岛分行") String bankName,
            @DefaultValue("示例科技有限公司") String accountName,
            @DefaultValue("0000 0000 0000 0000") String accountNo,
            @DefaultValue("转账附言请填写订单号") String remark) {}
}
