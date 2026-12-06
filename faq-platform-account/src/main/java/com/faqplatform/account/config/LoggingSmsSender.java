package com.faqplatform.account.config;

import com.faqplatform.core.spi.SmsSender;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Mock 短信通道：只写日志，不产生任何外部请求。
 *
 * <p>{@code faq.console.sms.mock-enabled=true}（默认）时由装配类选用，验证码直接打到日志，
 * 方便本机/私有化环境走完注册；生产切 false 后改用 {@link HttpSmsSender} 调真实网关。</p>
 */
public class LoggingSmsSender implements SmsSender {

    private static final Logger log = LoggerFactory.getLogger(LoggingSmsSender.class);

    private final boolean logCode;

    public LoggingSmsSender(boolean logCode) {
        this.logCode = logCode;
    }

    @Override
    public void send(String phone, String scene, String code) {
        if (logCode) {
            log.info("【开发短信】scene={} phone={} code={}", scene, phone, code);
        } else {
            log.info("短信通道未配置，验证码未投递：scene={} phone={}（把 faq.console.log-sms-code 设为 true 可在本地联调）", scene, phone);
        }
    }

    @Override
    public String name() {
        return "logging";
    }
}
