package com.faqplatform.config;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.security.SecurityScheme;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * OpenAPI 契约：只声明全局信息与两种鉴权方式，接口文档由 Controller 自动扫描生成。
 * <p>生产环境建议通过 {@code springdoc.api-docs.enabled=false} 关闭文档端点。</p>
 */
@Configuration
public class OpenApiConfig {

    @Bean
    public OpenAPI faqPlatformOpenApi() {
        return new OpenAPI()
                .info(new Info()
                        .title("FAQ Platform API")
                        .version("v1")
                        .description("多租户 FAQ 智能问答中台。"
                                + "管理端使用 X-Admin-Token（令牌绑定租户），"
                                + "开放接口使用 appId + HMAC-SHA256 签名。"))
                .components(new Components()
                        .addSecuritySchemes("admin-token", new SecurityScheme()
                                .type(SecurityScheme.Type.APIKEY)
                                .in(SecurityScheme.In.HEADER)
                                .name("X-Admin-Token")
                                .description("管理端令牌，租户由令牌绑定"))
                        .addSecuritySchemes("app-signature", new SecurityScheme()
                                .type(SecurityScheme.Type.APIKEY)
                                .in(SecurityScheme.In.HEADER)
                                .name("X-Signature")
                                .description("开放接口 HMAC-SHA256 签名，配合 X-App-Id / X-Timestamp / X-Nonce")));
    }
}
