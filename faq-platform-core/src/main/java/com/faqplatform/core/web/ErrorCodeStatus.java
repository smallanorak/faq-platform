package com.faqplatform.core.web;

import com.faqplatform.core.exception.ErrorCode;
import org.springframework.http.HttpStatus;

/**
 * 错误码到 HTTP 状态码的唯一映射。
 * <p>过滤器与全局异常处理器共用：前者在 DispatcherServlet 之前写响应，拿不到 {@code @RestControllerAdvice}。</p>
 */
public final class ErrorCodeStatus {

    private ErrorCodeStatus() {}

    public static HttpStatus of(ErrorCode code) {
        return switch (code) {
            case OK -> HttpStatus.OK;
            case PARAM_INVALID, IMPORT_FAILED, TENANT_MISSING, USR_CODE_INVALID, BIL_REFUND_CHANNEL_FAILED -> HttpStatus
                    .BAD_REQUEST;
            case PAYLOAD_TOO_LARGE -> HttpStatus.PAYLOAD_TOO_LARGE;
            case NOT_FOUND, FAQ_NOT_FOUND -> HttpStatus.NOT_FOUND;
            case METHOD_NOT_ALLOWED -> HttpStatus.METHOD_NOT_ALLOWED;
            case TENANT_DISABLED,
                    ACCESS_DENIED,
                    USR_DISABLED,
                    USR_DEMO_READONLY,
                    BIL_PLAN_UNSUPPORTED,
                    BIL_MODEL_TIER_NOT_ALLOWED,
                    AUTH_IP_DENIED,
                    TENANT_MODE_DENIED -> HttpStatus.FORBIDDEN;
            case TENANT_QUOTA_EXCEEDED,
                    RATE_LIMITED,
                    USR_LOCKED,
                    USR_SMS_TOO_FREQUENT,
                    USR_REGISTER_LIMITED,
                    BIL_QUOTA_EXCEEDED -> HttpStatus.TOO_MANY_REQUESTS;
            case AUTH_SIGN_INVALID,
                    AUTH_TIMESTAMP_EXPIRED,
                    AUTH_NONCE_REPLAY,
                    USR_BAD_CREDENTIALS,
                    USR_LOGIN_REQUIRED -> HttpStatus.UNAUTHORIZED;
            case BIL_BALANCE_INSUFFICIENT -> HttpStatus.PAYMENT_REQUIRED;
            case BIL_METER_UNAVAILABLE, USR_SMS_UNAVAILABLE -> HttpStatus.SERVICE_UNAVAILABLE;
            case FAQ_CONFLICT,
                    FAQ_STATUS_INVALID,
                    IDEMPOTENT_IN_PROGRESS,
                    USR_PHONE_REGISTERED,
                    BIL_REFUND_CONFLICT,
                    BIL_REFUND_IDEMPOTENCY_CONFLICT -> HttpStatus.CONFLICT;
            case PLUGIN_UNAVAILABLE -> HttpStatus.SERVICE_UNAVAILABLE;
            case SYSTEM_ERROR -> HttpStatus.INTERNAL_SERVER_ERROR;
        };
    }
}
