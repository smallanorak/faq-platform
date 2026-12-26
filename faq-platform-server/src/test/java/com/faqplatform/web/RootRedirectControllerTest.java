package com.faqplatform.web;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

/**
 * 根路径跳转的两个分支：管理台开着就 302 到演示页，关着就 404。
 * 关闭时不做跳转，避免 302 到一个同样 404 的地址。
 */
class RootRedirectControllerTest {

    @Test
    void redirectsToDemoPageWhenAdminUiEnabled() {
        ResponseEntity<Void> response = new RootRedirectController(true).root();

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.FOUND);
        // 相对地址：挂在 /faq/ 子路径下反代时也不会丢前缀
        assertThat(response.getHeaders().getLocation()).hasToString("demo.html");
    }

    @Test
    void returnsNotFoundWhenAdminUiDisabled() {
        ResponseEntity<Void> response = new RootRedirectController(false).root();

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(response.getHeaders().getLocation()).isNull();
    }
}
