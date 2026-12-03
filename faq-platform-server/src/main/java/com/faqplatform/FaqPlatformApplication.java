package com.faqplatform;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * FAQ Platform 启动类。
 * <p>位于根包，组件扫描覆盖全部业务模块与插件实现。</p>
 */
@SpringBootApplication
public class FaqPlatformApplication {

    public static void main(String[] args) {
        SpringApplication.run(FaqPlatformApplication.class, args);
    }
}
