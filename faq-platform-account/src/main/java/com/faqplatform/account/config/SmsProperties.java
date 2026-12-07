package com.faqplatform.account.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * 短信通道配置：一个开关决定走真实 HTTP 网关还是只打日志的 mock。
 *
 * <p>mock 打开时验证码只写日志（手机号掩码），不发外部请求；验证码默认不打印，
 * 开发环境显式打开 {@code log-code} 便于联调；关闭 mock 后必须配置 {@code url}，
 * 否则启动失败而不是静默丢码。</p>
 *
 * @param mockEnabled         true=只打日志；false=走 {@code url}
 * @param url                 短信网关地址，接收 JSON：phone/scene/code/signName/templateCode
 * @param token               网关鉴权令牌，可空；非空时作为 Bearer
 * @param signName            短信签名，透传给网关
 * @param templateCode        模板编码，透传给网关
 * @param timeout             单次请求超时
 * @param logCode             mock 模式是否把验证码写日志；默认 false，仅 dev/联调显式开启
 * @param responseCodeField   业务响应码字段名，默认 code（大小写不敏感）；留空表示只看 HTTP 状态
 * @param responseSuccessCode 业务成功码，默认 0；仅当响应体出现 responseCodeField 时校验
 */
@ConfigurationProperties(prefix = "faq.console.sms")
public record SmsProperties(
        @DefaultValue("true") boolean mockEnabled,
        @DefaultValue("") String url,
        @DefaultValue("") String token,
        @DefaultValue("") String signName,
        @DefaultValue("") String templateCode,
        @DefaultValue("5s") Duration timeout,
        @DefaultValue("false") boolean logCode,
        @DefaultValue("code") String responseCodeField,
        @DefaultValue("0") String responseSuccessCode) {}
