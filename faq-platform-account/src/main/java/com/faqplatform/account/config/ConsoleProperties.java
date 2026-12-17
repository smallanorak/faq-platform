package com.faqplatform.account.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * 门户账号配置。
 *
 * <p>安全相关的三个值必须由环境变量注入，yml 里只放非敏感的默认值：
 * {@code phonePepper}（手机号哈希的 pepper，泄露即可反查号码空间）、
 * {@code secretKey}（手机号密文的主密钥，格式同 {@code faq.openapi.secret-key}）、
 * {@code cookieSecure}（https 部署必须打开）。</p>
 *
 * @param enabled            是否开启门户接口；关闭后 /api/v1/console/** 直接 404
 * @param cookieName         会话 Cookie 名
 * @param csrfCookieName     CSRF 双提交 Cookie 名
 * @param sessionTtl         会话有效期（滑动续期）
 * @param sessionRenewEvery  续期写库的最小间隔，避免每请求都写
 * @param smsTtl             验证码有效期
 * @param smsCooldown        同一手机号同一场景的重发间隔
 * @param smsMaxAttempts     验证码最多校验次数，达到即作废
 * @param smsPerIpPerHour    同一 IP 每小时最多发送次数
 * @param loginMaxFailures   连续登录失败上限
 * @param loginLockDuration  触达上限后的锁定时长
 * @param phonePepper        手机号哈希 pepper；为空时回落 secretKey，两者都空则用开发默认值并告警
 * @param secretKey          手机号密文主密钥（64 位十六进制）
 * @param trialDays          已废弃：试用档下线后不再赠送试用期，保留字段仅兼容存量 yml
 * @param trialPlan          已废弃：自助注册直接进 freePlan
 * @param freePlan           自助注册默认套餐编码
 * @param registerPerIpPerDay 同一 IP 每日最多注册账号数，防刷免费额度
 * @param logSmsCode         发码接口是否回显 devCode（仅本机联调开，生产必须关）
 * @param cookieSecure       会话 Cookie 是否加 Secure
 */
@ConfigurationProperties(prefix = "faq.console")
public record ConsoleProperties(
        @DefaultValue("true") boolean enabled,
        @DefaultValue("faq_console_session") String cookieName,
        @DefaultValue("faq_console_csrf") String csrfCookieName,
        @DefaultValue("7d") Duration sessionTtl,
        @DefaultValue("10m") Duration sessionRenewEvery,
        @DefaultValue("5m") Duration smsTtl,
        @DefaultValue("60s") Duration smsCooldown,
        @DefaultValue("5") int smsMaxAttempts,
        @DefaultValue("8") int smsPerIpPerHour,
        @DefaultValue("5") int loginMaxFailures,
        @DefaultValue("15m") Duration loginLockDuration,
        @DefaultValue("") String phonePepper,
        @DefaultValue("") String secretKey,
        @Deprecated @DefaultValue("0") int trialDays,
        @Deprecated @DefaultValue("TRIAL") String trialPlan,
        @DefaultValue("FREE") String freePlan,
        @DefaultValue("2") int registerPerIpPerDay,
        @DefaultValue("false") boolean logSmsCode,
        @DefaultValue("false") boolean cookieSecure) {}
