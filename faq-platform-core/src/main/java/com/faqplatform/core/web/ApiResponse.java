package com.faqplatform.core.web;

import com.faqplatform.core.context.TenantContext;
import com.faqplatform.core.exception.ErrorCode;

/**
 * 统一返回体。所有 HTTP 接口（含错误分支）都必须返回该结构。
 */
public record ApiResponse<T>(String code, String message, T data, String traceId) {

    public static <T> ApiResponse<T> ok(T data) {
        return new ApiResponse<>(ErrorCode.OK.code(), ErrorCode.OK.message(), data, TenantContext.traceId());
    }

    public static ApiResponse<Void> fail(ErrorCode errorCode, String message) {
        return new ApiResponse<>(errorCode.code(), message, null, TenantContext.traceId());
    }
}
