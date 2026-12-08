package com.faqplatform.web;

import java.net.URI;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;

/**
 * 管理台入口：{@code /admin}、{@code /admin/} 跳到 {@code /admin/index.html}。
 *
 * <p>管理台是独立 Vue 工程构建出的前端，静态目录没有 welcome page，直接访问
 * {@code /admin/} 会 404。这里补一个 302；前端使用 history 路由，因此再补一个
 * 无扩展名路径的 forward，保证刷新 {@code /admin/faq} 等页面时不落到 404。
 * {@code /admin/assets/**} 带扩展名，仍由静态资源处理器直接返回。</p>
 *
 * <p>{@code /admin.html} 只保留兼容跳转，不再提供单文件静态管理台。</p>
 */
@Controller
public class AdminEntryController {

    @GetMapping({"/admin", "/admin/", "/admin.html"})
    public ResponseEntity<Void> entry() {
        return ResponseEntity.status(HttpStatus.FOUND)
                .location(URI.create("/admin/index.html"))
                .build();
    }

    @GetMapping("/admin/{path:[^\\.]*}")
    public String historyRoute() {
        return "forward:/admin/index.html";
    }
}
