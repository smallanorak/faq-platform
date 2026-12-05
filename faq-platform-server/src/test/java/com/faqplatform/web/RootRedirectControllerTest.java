package com.faqplatform.web;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 根路径跳转的两个分支：管理台开着就 302 到演示页，关着就 404。
 * 后者是刻意的——302 到一个同样 404 的地址，会让「功能已关闭」看起来像「链接坏了」。
 */
class RootRedirectControllerTest {

    @Test
    void redirectsToDemoPageWhenAdminUiEnabled() {
        ResponseEntity<Void> response = new RootRedirectController(true).root();

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.FOUND);
        assertThat(response.getHeaders().getLocation()).hasToString("/demo.html");
    }

    @Test
    void returnsNotFoundWhenAdminUiDisabled() {
        ResponseEntity<Void> response = new RootRedirectController(false).root();

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(response.getHeaders().getLocation()).isNull();
    }
}
