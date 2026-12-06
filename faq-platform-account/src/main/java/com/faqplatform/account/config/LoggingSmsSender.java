package com.faqplatform.account.config;

import com.faqplatform.core.spi.SmsSender;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Mock 短信通道：只写日志，不产生任何外部请求。
 *
 * <p>{@code faq.console.sms.mock-enabled=true} 时由装配类选用，手机号始终掩码；
 * 验证码仅在 {@code faq.console.sms.log-code=true} 时输出，避免默认把可用验证码落到日志。
 * 生产环境由装配类强制拒绝 mock，真实发送走 {@link HttpSmsSender}。</p>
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
            log.info("【开发短信】scene={} phone={} code={}", scene, mask(phone), code);
        } else {
            log.info("短信通道未配置，验证码未投递：scene={} phone={}（本地联调可把 faq.console.sms.log-code 设为 true）",
                    scene,
                    mask(phone));
        }
    }

    @Override
    public String name() {
        return "logging";
    }

    private static String mask(String phone) {
        if (phone == null || phone.length() < 7) {
            return phone;
        }
        return phone.substring(0, 3) + "****" + phone.substring(phone.length() - 4);
    }
}
