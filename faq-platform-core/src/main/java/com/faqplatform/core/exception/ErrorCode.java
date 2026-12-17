package com.faqplatform.core.exception;

/**
 * 全局错误码。按域编号：SYS / PARAM / TENANT / AUTH / RATE / FAQ / PLUGIN / IMPORT / USR / BIL。
 */
public enum ErrorCode {
    OK("OK", "success"),

    SYSTEM_ERROR("SYS500", "系统异常，请稍后重试"),
    PARAM_INVALID("PARAM400", "参数校验失败"),
    NOT_FOUND("NOTFOUND404", "请求的资源不存在"),
    METHOD_NOT_ALLOWED("METHOD405", "请求方法不被支持"),

    TENANT_MISSING("TENANT400", "缺少租户上下文"),
    TENANT_DISABLED("TENANT403", "租户已被禁用"),
    ACCESS_DENIED("ACCESS403", "当前角色无权执行该操作"),
    TENANT_QUOTA_EXCEEDED("TENANT429", "租户配额已用尽"),
    TENANT_MODE_DENIED("TENANT403", "当前租户接入模式未开放对话入口"),

    AUTH_SIGN_INVALID("AUTH401", "签名校验失败"),
    AUTH_TIMESTAMP_EXPIRED("AUTH402", "请求时间戳超出允许范围"),
    AUTH_NONCE_REPLAY("AUTH403", "重复的请求随机数"),
    AUTH_IP_DENIED("AUTH406", "来源 IP 不在应用白名单内"),

    RATE_LIMITED("RATE429", "请求过于频繁，请稍后重试"),

    FAQ_NOT_FOUND("FAQ404", "FAQ 不存在"),
    FAQ_CONFLICT("FAQ409", "同租户下已存在相同问题"),
    FAQ_STATUS_INVALID("FAQ409S", "当前状态不允许该操作"),

    IDEMPOTENT_IN_PROGRESS("IDEMPOTENT409", "相同 Idempotency-Key 的请求正在处理中，请稍后用同一个键重试"),

    USR_CODE_INVALID("USR1001", "验证码错误或已失效"),
    USR_LOCKED("USR1002", "账号已锁定，请稍后再试"),
    USR_PHONE_REGISTERED("USR1003", "手机号已注册，请直接登录"),
    USR_BAD_CREDENTIALS("USR1004", "手机号或密码不正确"),
    USR_SMS_TOO_FREQUENT("USR1005", "验证码发送过于频繁，请稍后再试"),
    USR_DISABLED("USR1006", "账号已被禁用"),
    USR_LOGIN_REQUIRED("USR1007", "请先登录"),
    USR_SMS_UNAVAILABLE("USR1008", "短信通道暂不可用，请稍后重试或联系客服"),
    USR_REGISTER_LIMITED("USR1009", "当前网络注册账号过多，请明日再试"),
    USR_DEMO_READONLY("USR1010", "演示账号为只读，注册后可使用完整功能"),

    BIL_QUOTA_EXCEEDED("BIL2001", "套餐额度已用尽"),
    BIL_PLAN_UNSUPPORTED("BIL2002", "当前套餐不支持该能力"),
    BIL_BALANCE_INSUFFICIENT("BIL2003", "余额不足"),
    BIL_METER_UNAVAILABLE("BIL2004", "计费计量暂不可用"),
    BIL_REFUND_CONFLICT("BIL_REFUND_CONFLICT", "可退金额或订单状态已变化，请刷新后重试"),
    BIL_REFUND_IDEMPOTENCY_CONFLICT("BIL_REFUND_IDEMPOTENCY_CONFLICT", "Idempotency-Key 已用于其他退款请求"),
    BIL_REFUND_CHANNEL_FAILED("BIL_REFUND_CHANNEL_FAILED", "渠道退款失败"),
    BIL_MODEL_TIER_NOT_ALLOWED("BIL2005", "当前套餐不支持该模型档位，请升级后使用"),

    PLUGIN_UNAVAILABLE("PLUGIN503", "插件不可用"),
    IMPORT_FAILED("IMPORT400", "导入失败"),
    PAYLOAD_TOO_LARGE("PAYLOAD413", "请求体超过允许大小");

    private final String code;
    private final String message;

    ErrorCode(String code, String message) {
        this.code = code;
        this.message = message;
    }

    public String code() {
        return code;
    }

    public String message() {
        return message;
    }
}
