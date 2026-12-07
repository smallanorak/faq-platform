package com.faqplatform.core.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import com.faqplatform.core.exception.ErrorCode;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

/**
 * 错误码到 HTTP 状态的映射必须逐个显式覆盖，避免字符串前缀/后缀匹配带来的错位。
 */
class ErrorCodeStatusTest {

    @Test
    void mapsEveryErrorCode() {
        assertEquals(HttpStatus.OK, ErrorCodeStatus.of(ErrorCode.OK));
        assertEquals(HttpStatus.INTERNAL_SERVER_ERROR, ErrorCodeStatus.of(ErrorCode.SYSTEM_ERROR));
        assertEquals(HttpStatus.BAD_REQUEST, ErrorCodeStatus.of(ErrorCode.PARAM_INVALID));
        assertEquals(HttpStatus.BAD_REQUEST, ErrorCodeStatus.of(ErrorCode.TENANT_MISSING));
        assertEquals(HttpStatus.FORBIDDEN, ErrorCodeStatus.of(ErrorCode.TENANT_DISABLED));
        assertEquals(HttpStatus.TOO_MANY_REQUESTS, ErrorCodeStatus.of(ErrorCode.TENANT_QUOTA_EXCEEDED));
        assertEquals(HttpStatus.UNAUTHORIZED, ErrorCodeStatus.of(ErrorCode.AUTH_SIGN_INVALID));
        assertEquals(HttpStatus.UNAUTHORIZED, ErrorCodeStatus.of(ErrorCode.AUTH_TIMESTAMP_EXPIRED));
        assertEquals(HttpStatus.UNAUTHORIZED, ErrorCodeStatus.of(ErrorCode.AUTH_NONCE_REPLAY));
        assertEquals(HttpStatus.TOO_MANY_REQUESTS, ErrorCodeStatus.of(ErrorCode.RATE_LIMITED));
        assertEquals(HttpStatus.NOT_FOUND, ErrorCodeStatus.of(ErrorCode.FAQ_NOT_FOUND));
        assertEquals(HttpStatus.CONFLICT, ErrorCodeStatus.of(ErrorCode.FAQ_CONFLICT));
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, ErrorCodeStatus.of(ErrorCode.PLUGIN_UNAVAILABLE));
        assertEquals(HttpStatus.BAD_REQUEST, ErrorCodeStatus.of(ErrorCode.IMPORT_FAILED));
        assertEquals(HttpStatus.CONFLICT, ErrorCodeStatus.of(ErrorCode.BIL_REFUND_CONFLICT));
        assertEquals(HttpStatus.CONFLICT, ErrorCodeStatus.of(ErrorCode.BIL_REFUND_IDEMPOTENCY_CONFLICT));
        assertEquals(HttpStatus.BAD_REQUEST, ErrorCodeStatus.of(ErrorCode.BIL_REFUND_CHANNEL_FAILED));
    }

    @Test
    void everyCodeHasMapping() {
        for (ErrorCode code : ErrorCode.values()) {
            assertNotNull(ErrorCodeStatus.of(code), "错误码缺少 HTTP 状态映射：" + code);
        }
    }
}
