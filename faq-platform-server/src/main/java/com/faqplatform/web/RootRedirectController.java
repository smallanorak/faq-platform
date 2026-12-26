package com.faqplatform.web;

import java.net.URI;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 根路径落地页：访问 {@code /} 时跳到演示页。
 *
 * <p>访问域名根路径是常见操作，此前这里返回 404，而演示页地址是 {@code /demo.html}，
 * 使用者容易以为服务没起来。这里补一个 302，不新增页面与静态资源。</p>
 *
 * <p>与 {@code /admin.html}、{@code /demo.html} 共用 {@code faq.admin-ui.enabled} 开关：
 * 关闭管理台时根路径也返回 404，避免 302 到一个同样 404 的地址。</p>
 */
@RestController
public class RootRedirectController {

    private final boolean adminUiEnabled;

    public RootRedirectController(@Value("${faq.admin-ui.enabled:true}") boolean adminUiEnabled) {
        this.adminUiEnabled = adminUiEnabled;
    }

    @GetMapping("/")
    public ResponseEntity<Void> root() {
        if (!adminUiEnabled) {
            return ResponseEntity.notFound().build();
        }
        // 用相对地址：服务被挂在 /faq/ 这类子路径下反代时，
        // 绝对地址 /demo.html 会跳出前缀（实际是 404）。相对地址由浏览器按当前目录补全，
        // 直接访问根路径与经过 /faq/ 反代都能落到正确的演示页。
        return ResponseEntity.status(HttpStatus.FOUND)
                .location(URI.create("demo.html"))
                .build();
    }
}
