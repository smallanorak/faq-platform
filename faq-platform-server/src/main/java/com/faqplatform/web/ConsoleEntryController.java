package com.faqplatform.web;

import java.net.URI;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 门户入口：{@code /console} 与 {@code /console/} 跳到 {@code /console/index.html}。
 *
 * <p>门户是独立的 Vue 构建产物，静态目录本身不提供 welcome page，直接访问
 * {@code /console/} 会 404。这里只补一个 302，其余路由走 hash，不需要 SPA fallback。
 * 与 {@code faq.console.enabled} 联动：关闭门户时入口同样返回 404。</p>
 */
@RestController
public class ConsoleEntryController {

    private final boolean consoleEnabled;

    public ConsoleEntryController(@Value("${faq.console.enabled:true}") boolean consoleEnabled) {
        this.consoleEnabled = consoleEnabled;
    }

    @GetMapping({"/console", "/console/"})
    public ResponseEntity<Void> entry() {
        if (!consoleEnabled) {
            return ResponseEntity.notFound().build();
        }
        return ResponseEntity.status(HttpStatus.FOUND)
                .location(URI.create("/console/index.html"))
                .build();
    }
}
