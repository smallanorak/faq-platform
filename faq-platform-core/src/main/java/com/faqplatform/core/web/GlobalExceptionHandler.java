package com.faqplatform.core.web;

import com.faqplatform.core.exception.BizException;
import com.faqplatform.core.exception.ErrorCode;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.ConstraintViolationException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.FieldError;
import org.springframework.web.ErrorResponse;
import org.springframework.web.ErrorResponseException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

/**
 * 全局异常处理：把异常转换为统一返回体，禁止把堆栈返回给调用方。
 * <p>客户端错误（请求体非法 / 参数类型不匹配 / 路径不存在 / 方法不支持）必须返回 4xx，
 * 只有真正未预期的异常才归 500；这些分支只打一行日志，不打堆栈，避免淹没真实故障。</p>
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
        return ResponseEntity.status(ErrorCodeStatus.of(code)).body(ApiResponse.fail(code, ex.getMessage()));
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ApiResponse<Void>> handleValidation(MethodArgumentNotValidException ex) {
        FieldError fieldError = ex.getBindingResult().getFieldError();
        String message = fieldError == null
                ? ErrorCode.PARAM_INVALID.message()
                : fieldError.getField() + " " + fieldError.getDefaultMessage();
        return ResponseEntity.badRequest().body(ApiResponse.fail(ErrorCode.PARAM_INVALID, message));
    }

    @ExceptionHandler(ConstraintViolationException.class)
    public ResponseEntity<ApiResponse<Void>> handleConstraint(ConstraintViolationException ex) {
        String message = ex.getConstraintViolations().stream()
                .findFirst()
                .map(violation -> lastNode(violation) + " " + violation.getMessage())
                .orElse(ErrorCode.PARAM_INVALID.message());
        log.info("参数约束不满足：{}", message);
        return ResponseEntity.badRequest().body(ApiResponse.fail(ErrorCode.PARAM_INVALID, message));
    }

    /**
     * 取属性路径的最后一段。{@code page.size} 这类路径直接给调用方看可读性最好，
     * 完整路径里含类名与方法名，对调用方没有意义。
     */
    private static String lastNode(ConstraintViolation<?> violation) {
        String path = violation.getPropertyPath().toString();
        int dot = path.lastIndexOf('.');
        return dot < 0 ? path : path.substring(dot + 1);
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ApiResponse<Void>> handleUnreadable(HttpMessageNotReadableException ex) {
        log.info("请求体无法解析：{}", ex.getMostSpecificCause().getMessage());
        return ResponseEntity.badRequest().body(ApiResponse.fail(ErrorCode.PARAM_INVALID, "请求体格式非法"));
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<ApiResponse<Void>> handleTypeMismatch(MethodArgumentTypeMismatchException ex) {
        log.info("参数类型不匹配：{}={}", ex.getName(), ex.getValue());
        return ResponseEntity.badRequest().body(ApiResponse.fail(ErrorCode.PARAM_INVALID, ex.getName() + " 取值非法"));
    }

    /**
     * Spring MVC 自带的客户端错误（404 路径不存在、405 方法不支持、415 媒体类型不支持等）。
     * 统一按框架给出的状态码返回，避免全部落到 500。
     */
    @ExceptionHandler(ErrorResponseException.class)
    public ResponseEntity<ApiResponse<Void>> handleFramework(ErrorResponseException ex) {
        return clientError(
                ex.getStatusCode().value(),
                ex.getHeaders(),
                ex.getBody() == null ? null : ex.getBody().getDetail());
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiResponse<Void>> handleUnknown(Exception ex) {
        // ServletException 系的绑定异常（如缺失必填参数）同样实现了 ErrorResponse，按 4xx 返回
        if (ex instanceof ErrorResponse errorResponse
                && errorResponse.getStatusCode().is4xxClientError()) {
            return clientError(
                    errorResponse.getStatusCode().value(),
                    errorResponse.getHeaders(),
                    errorResponse.getBody() == null
                            ? null
                            : errorResponse.getBody().getDetail());
        }
        log.error("未预期异常", ex);
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(ApiResponse.fail(ErrorCode.SYSTEM_ERROR, ErrorCode.SYSTEM_ERROR.message()));
    }

    private ResponseEntity<ApiResponse<Void>> clientError(int rawStatus, HttpHeaders headers, String detail) {
        HttpStatus status = HttpStatus.resolve(rawStatus);
        if (status == null || !status.is4xxClientError()) {
            status = HttpStatus.BAD_REQUEST;
        }
        ErrorCode code =
                switch (status) {
                    case NOT_FOUND -> ErrorCode.NOT_FOUND;
                    case METHOD_NOT_ALLOWED -> ErrorCode.METHOD_NOT_ALLOWED;
                    default -> ErrorCode.PARAM_INVALID;
                };
        log.info("请求被拒绝：{} {}", status.value(), detail);
        ResponseEntity.BodyBuilder builder = ResponseEntity.status(status);
        if (headers != null && headers.containsKey(HttpHeaders.ALLOW)) {
            builder.header(HttpHeaders.ALLOW, headers.getFirst(HttpHeaders.ALLOW));
        }
        return builder.body(ApiResponse.fail(code, code.message()));
    }
}
