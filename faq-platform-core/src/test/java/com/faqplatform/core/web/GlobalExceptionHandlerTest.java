package com.faqplatform.core.web;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.ErrorResponseException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 客户端错误必须映射为 4xx，只有未预期异常才归 500。
 */
class GlobalExceptionHandlerTest {

    private final GlobalExceptionHandler handler = new GlobalExceptionHandler();

    @Test
    void unreadableBodyIs400() {
        ResponseEntity<ApiResponse<Void>> response = handler.handleUnreadable(
                new HttpMessageNotReadableException("bad json", new IOException("unexpected end")));

        assertEquals(HttpStatus.BAD_REQUEST, response.getStatusCode());
        assertEquals("PARAM400", body(response).code());
    }

    @Test
    void typeMismatchIs400() {
        ResponseEntity<ApiResponse<Void>> response = handler.handleTypeMismatch(
                new MethodArgumentTypeMismatchException("abc", Integer.class, "days", null,
                        new NumberFormatException("abc")));

        assertEquals(HttpStatus.BAD_REQUEST, response.getStatusCode());
        assertTrue(body(response).message().contains("days"));
    }

    @Test
    void genericClientErrorKeepsStatus() {
        ResponseEntity<ApiResponse<Void>> response = handler.handleUnknown(
                new ResponseStatusException(HttpStatus.BAD_REQUEST, "缺失必填参数 tenantId"));

        assertEquals(HttpStatus.BAD_REQUEST, response.getStatusCode());
        assertEquals("PARAM400", body(response).code());
    }

    @Test
    void unexpectedExceptionIs500() {
        ResponseEntity<ApiResponse<Void>> response = handler.handleUnknown(new IllegalStateException("boom"));

        assertEquals(HttpStatus.INTERNAL_SERVER_ERROR, response.getStatusCode());
        assertEquals("SYS500", body(response).code());
    }

    @Test
    void unknownPathIs404() {
        ResponseEntity<ApiResponse<Void>> response = handler.handleFramework(
                new ErrorResponseException(HttpStatus.NOT_FOUND));

        assertEquals(HttpStatus.NOT_FOUND, response.getStatusCode());
        assertEquals("NOTFOUND404", body(response).code());
    }

    @Test
    void unsupportedMethodIs405() {
        ResponseEntity<ApiResponse<Void>> response = handler.handleFramework(
                new ErrorResponseException(HttpStatus.METHOD_NOT_ALLOWED));

        assertEquals(HttpStatus.METHOD_NOT_ALLOWED, response.getStatusCode());
        assertEquals("METHOD405", body(response).code());
    }

    private ApiResponse<Void> body(ResponseEntity<ApiResponse<Void>> response) {
        ApiResponse<Void> body = response.getBody();
        assertNotNull(body);
        return body;
    }
}
