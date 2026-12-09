package com.faqplatform.web;

import java.net.URI;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;

/**
 * 管理台入口：{@code /admin}、{@code /admin/}、{@code /admin.html} 跳到 {@code /admin/index.html}。
 *
 * <p>管理台是独立 Vue 工程构建出的前端，静态目录没有 welcome page，直接访问
 * {@code /admin/} 会 404。这里补 302；前端使用 history 路由，因此再补一个
 * 无扩展名路径的 forward，保证刷新 {@code /admin/faq} 等页面时不落到 404。
 * {@code /admin/assets/**} 带扩展名，仍由静态资源处理器直接返回。</p>
 *
 * <p>线上 nginx 把 {@code /faq/} 反代到业务端口时剥掉了前缀，绝对路径 Location
 * （{@code /admin/index.html}）会把浏览器带到域名根路径下从而 404。这里统一用相对
 * Location：{@code /admin/} 返 {@code index.html}，{@code /admin} 与 {@code /admin.html}
 * 返 {@code admin/}，浏览器按当前地址自行拼出带前缀的正确地址。</p>
 */
@Controller
public class AdminEntryController {

    @GetMapping("/admin/")
    public ResponseEntity<Void> entryWithSlash() {
        return redirect("index.html");
    }

    @GetMapping({"/admin", "/admin.html"})
    public ResponseEntity<Void> entry() {
        return redirect("admin/");
    }

    @GetMapping("/admin/{path:[^\\.]*}")
    public String historyRoute() {
        return "forward:/admin/index.html";
    }

    private static ResponseEntity<Void> redirect(String relativeLocation) {
        return ResponseEntity.status(HttpStatus.FOUND)
                .location(URI.create(relativeLocation))
                .build();
    }
}
