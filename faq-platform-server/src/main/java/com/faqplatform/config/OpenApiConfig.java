package com.faqplatform.config;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.security.SecurityScheme;
import org.springdoc.core.models.GroupedOpenApi;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * OpenAPI 契约：声明全局信息、三种鉴权方式与三个文档分组。
 * <p>接口文档由 Controller 自动扫描生成，鉴权由各 Controller 上的 {@code @SecurityRequirement} 标注。</p>
 * <p>生产环境建议通过 {@code springdoc.api-docs.enabled=false} 关闭文档端点。</p>
 */
@Configuration
public class OpenApiConfig {

    /**
     * 开放接口的四个签名头不是单个 APIKEY 能满足的，此处以 X-Signature 作为入口，
     * 其余三个头在 {@code /openapi/v1/qa/*} 的接口参数里单独声明。
     */
    @Bean
    public OpenAPI faqPlatformOpenApi() {
        return new OpenAPI()
                .info(
                        new Info()
                                .title("FAQ Platform API")
                                .version("v1")
                                .description(
                                        """
                                面向全行业的 FAQ + 智能客服 AI 应用落地平台。

                                ## 怎么填令牌

                                右上角 **Authorize** 里分别填入，填一次即可，页面刷新不丢：

                                - **admin-token** → `X-Admin-Token`，本地默认 `local-admin-token`，租户由令牌绑定
                                - **platform-token** → `X-Platform-Token`，本地默认 `local-platform-token`，跨租户治理
                                - **app-signature** → `X-Signature`，开放接口的 HMAC 签名

                                ## 开放接口的签名

                                `/openapi/v1/qa/*` 需要四个头：`X-App-Id`、`X-Timestamp`（毫秒）、`X-Nonce`、`X-Signature`。
                                其中 `X-Signature` 是 HMAC-SHA256，**在页面上手算不现实**，本机自测请用
                                `scripts/qa-demo.ps1`（自动算签名），或参考 `docs/接入指南-外部系统.md` 里的三语言示例。
                                """))
                .components(new Components()
                        .addSecuritySchemes(
                                "admin-token",
                                new SecurityScheme()
                                        .type(SecurityScheme.Type.APIKEY)
                                        .in(SecurityScheme.In.HEADER)
                                        .name("X-Admin-Token")
                                        .description("管理端令牌，租户由令牌绑定。本地默认 local-admin-token"))
                        .addSecuritySchemes(
                                "platform-token",
                                new SecurityScheme()
                                        .type(SecurityScheme.Type.APIKEY)
                                        .in(SecurityScheme.In.HEADER)
                                        .name("X-Platform-Token")
                                        .description("平台端令牌，跨租户治理与接入凭据签发。本地默认 local-platform-token"))
                        .addSecuritySchemes(
                                "app-signature",
                                new SecurityScheme()
                                        .type(SecurityScheme.Type.APIKEY)
                                        .in(SecurityScheme.In.HEADER)
                                        .name("X-Signature")
                                        .description("开放接口 HMAC-SHA256 签名，配合 X-App-Id / X-Timestamp / X-Nonce")));
    }

    /** 管理端：租户内的 FAQ、分类、审批、统计、审计。 */
    @Bean
    public GroupedOpenApi adminApi() {
        return GroupedOpenApi.builder()
                .group("admin-租户管理")
                .pathsToMatch("/api/v1/tenant/**")
                .build();
    }

    /** 平台端：跨租户治理与接入凭据签发。 */
    @Bean
    public GroupedOpenApi platformApi() {
        return GroupedOpenApi.builder()
                .group("platform-平台治理")
                .pathsToMatch("/api/v1/platform/**")
                .build();
    }

    /** 开放接口：给外部系统的问答与反馈。 */
    @Bean
    public GroupedOpenApi openApi() {
        return GroupedOpenApi.builder()
                .group("openapi-外部接入")
                .pathsToMatch("/openapi/**")
                .build();
    }
}
