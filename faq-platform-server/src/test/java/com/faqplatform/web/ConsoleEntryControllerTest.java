package com.faqplatform.web;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

/**
 * 门户入口的两个分支：门户开着就 302 到构建产物首页，关着就 404。
 * 静态目录没有 welcome page，不补这个跳转时 {@code /console/} 会直接 404。
 */
class ConsoleEntryControllerTest {

    @Test
    void redirectsToConsoleIndexWhenEnabled() {
        ResponseEntity<Void> response = new ConsoleEntryController(true).entry();

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.FOUND);
        assertThat(response.getHeaders().getLocation()).hasToString("/console/index.html");
    }

    @Test
    void returnsNotFoundWhenConsoleDisabled() {
        ResponseEntity<Void> response = new ConsoleEntryController(false).entry();

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(response.getHeaders().getLocation()).isNull();
    }
}
