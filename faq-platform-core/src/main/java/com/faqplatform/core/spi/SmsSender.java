package com.faqplatform.core.spi;

/**
 * 短信发送出口。默认实现只打日志（开发/私有化无通道时仍能走完注册流程），
 * 接入阿里云/腾讯云时新增一个实现并声明为 Bean 即可覆盖，不改注册逻辑。
 */
public interface SmsSender {

    /**
     * 发送验证码。
     *
     * @param phone 手机号明文，仅用于投递，不落库
     * @param scene REGISTER / LOGIN / RESET / BIND
     * @param code  6 位数字验证码
     */
    void send(String phone, String scene, String code);

    /** 实现名，用于排障日志区分当前生效的通道。 */
    default String name() {
        return "sms";
    }
}
