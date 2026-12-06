package com.faqplatform.account.config;

import com.faqplatform.core.spi.SmsSender;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Mock 短信通道：只写日志，不产生任何外部请求。
 *
 * <p>{@code faq.console.sms.mock-enabled=true} 时由装配类选用，手机号始终掩码；
 * 验证码默认输出到日志，联调时直接看 {@code /var/log/apps/faq.log} 即可取码。
 * 投屏演示等场景可显式设 {@code faq.console.sms.log-code=false} 关闭。
 * 生产环境由装配类强制拒绝 mock，真实发送走 {@link HttpSmsSender}，因此不会把真实验证码写进日志。</p>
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
            log.info("【开发短信】mock 通道未外发，验证码仅打印在此：scene={} phone={} code={}", scene, mask(phone), code);
        } else {
            log.info("【开发短信】mock 通道未外发：scene={} phone={}，验证码未打印（faq.console.sms.log-code=false）", scene, mask(phone));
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
