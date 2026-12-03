package com.faqplatform.core.web;

import com.faqplatform.core.exception.BizException;
import com.faqplatform.core.exception.ErrorCode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * 全局异常处理：把异常转换为统一返回体，禁止把堆栈返回给调用方。
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    @ExceptionHandler(BizException.class)
    public ResponseEntity<ApiResponse<Void>> handleBiz(BizException ex) {
        ErrorCode code = ex.errorCode();
        if (code == ErrorCode.SYSTEM_ERROR) {
            log.error("业务异常：{}", ex.getMessage(), ex);
        } else {
            log.info("业务异常：{} {}", code.code(), ex.getMessage());
        }
        return ResponseEntity.status(toStatus(code))
                .body(ApiResponse.fail(code, ex.getMessage()));
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ApiResponse<Void>> handleValidation(MethodArgumentNotValidException ex) {
        FieldError fieldError = ex.getBindingResult().getFieldError();
        String message = fieldError == null
                ? ErrorCode.PARAM_INVALID.message()
                : fieldError.getField() + " " + fieldError.getDefaultMessage();
        return ResponseEntity.badRequest().body(ApiResponse.fail(ErrorCode.PARAM_INVALID, message));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiResponse<Void>> handleUnknown(Exception ex) {
        log.error("未预期异常", ex);
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(ApiResponse.fail(ErrorCode.SYSTEM_ERROR, ErrorCode.SYSTEM_ERROR.message()));
    }

    private HttpStatus toStatus(ErrorCode code) {
        String value = code.code();
        if (value.startsWith("AUTH")) {
            return HttpStatus.UNAUTHORIZED;
        }
        if (value.startsWith("TENANT429") || value.startsWith("RATE")) {
            return HttpStatus.TOO_MANY_REQUESTS;
        }
        if (value.startsWith("TENANT403")) {
            return HttpStatus.FORBIDDEN;
        }
        if (value.endsWith("404")) {
            return HttpStatus.NOT_FOUND;
        }
        if (value.startsWith("PARAM") || value.startsWith("IMPORT") || value.endsWith("409")) {
            return HttpStatus.BAD_REQUEST;
        }
        if (value.startsWith("PLUGIN")) {
            return HttpStatus.SERVICE_UNAVAILABLE;
        }
        return HttpStatus.INTERNAL_SERVER_ERROR;
    }
}
