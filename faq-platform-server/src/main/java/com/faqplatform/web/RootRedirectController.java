package com.faqplatform.web;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.net.URI;

/**
 * 根路径落地页：访问 {@code /} 时跳到演示页。
 *
 * <p>任何人（包括演示时的评审者）习惯性敲域名根路径，此前这里返回 404，
 * 而文档说的是 {@code /demo.html}——第一印象就是白屏。这里补一个 302，
 * 不新增页面、不新增静态资源。</p>
 *
 * <p>与 {@code /admin.html}、{@code /demo.html} 共用 {@code faq.admin-ui.enabled} 开关：
 * 关闭管理台时根路径也返回 404，避免 302 到一个同样 404 的地址，把「已关闭」伪装成「链接坏了」。</p>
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
        return ResponseEntity.status(HttpStatus.FOUND)
                .location(URI.create("/demo.html"))
                .build();
    }
}
