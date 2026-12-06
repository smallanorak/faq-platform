package com.faqplatform.account.config;

import com.faqplatform.core.spi.SmsSender;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 缺省短信通道：只写日志，不产生任何外部请求。
 *
 * <p>私有化/本机联调没有短信资质时，把 {@code faq.console.log-sms-code=true} 打开即可从日志
 * 或发码接口的 {@code devCode} 拿到验证码走完注册。生产接入阿里云/腾讯云时新增一个
 * {@link SmsSender} 实现并声明为 Bean，本类因 {@code @ConditionalOnMissingBean} 自动让位。</p>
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
