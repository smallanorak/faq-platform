package com.faqplatform.account.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** 真实短信通道：JSON 字段、Bearer 和失败暴露。 */
class HttpSmsSenderTest {

    private final ObjectMapper mapper = new ObjectMapper();

    private HttpServer server;
    private final AtomicReference<String> body = new AtomicReference<>();
    private final AtomicReference<String> responseBody = new AtomicReference<>("{}");
    private final AtomicReference<String> authorization = new AtomicReference<>();
    private volatile int status = 200;

    @BeforeEach
    void setUp() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/sms", exchange -> {
            body.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
            byte[] response = responseBody.get().getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, response.length);
            exchange.getResponseBody().write(response);
            exchange.close();
        });
        server.start();
    }

    @AfterEach
    void tearDown() {
        server.stop(0);
    }

    @Test
    void postsVerificationCodeAsJsonWithBearerToken() throws Exception {
        HttpSmsSender sender = sender("secret-token");

        sender.send("13800138000", "REGISTER", "123456");

        JsonNode json = mapper.readTree(body.get());
        assertThat(json.get("phone").asText()).isEqualTo("13800138000");
        assertThat(json.get("scene").asText()).isEqualTo("REGISTER");
        assertThat(json.get("code").asText()).isEqualTo("123456");
        assertThat(json.get("signName").asText()).isEqualTo("FAQ");
        assertThat(json.get("templateCode").asText()).isEqualTo("TPL-1");
        assertThat(authorization.get()).isEqualTo("Bearer secret-token");
        assertThat(sender.name()).isEqualTo("http");
    }

    @Test
    void omitsAuthorizationWhenTokenBlank() {
        HttpSmsSender sender = new HttpSmsSender(
                new SmsProperties(false, url(), "", "FAQ", "TPL-1", Duration.ofSeconds(3), false, "code", "0"));

        sender.send("13800138000", "REGISTER", "123456");

        assertThat(authorization.get()).isNull();
    }

    @Test
    void raisesWhenGatewayRejects() {
        status = 500;
        HttpSmsSender sender = sender("secret-token");

        assertThatThrownBy(() -> sender.send("13800138000", "REGISTER", "123456"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("500");
    }

    @Test
    void raisesWhenHttp200HasBusinessError() {
        responseBody.set("{\"code\":1001,\"message\":\"签名不匹配\"}");
        HttpSmsSender sender = sender("secret-token");

        assertThatThrownBy(() -> sender.send("13800138000", "REGISTER", "123456"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("业务失败");
    }

    @Test
    void raisesWhenSuccessFlagIsFalse() {
        responseBody.set("{\"success\":false,\"message\":\"余额不足\"}");
        HttpSmsSender sender = sender("secret-token");

        assertThatThrownBy(() -> sender.send("13800138000", "REGISTER", "123456"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("业务失败");
    }

    @Test
    void acceptsConfiguredBusinessSuccessCode() {
        responseBody.set("{\"Code\":\"OK\"}");
        HttpSmsSender sender = new HttpSmsSender(new SmsProperties(
                false, url(), "secret-token", "FAQ", "TPL-1", Duration.ofSeconds(3), false, "code", "OK"));

        sender.send("13800138000", "REGISTER", "123456");

        assertThat(body.get()).contains("\"REGISTER\"");
    }

    private HttpSmsSender sender(String token) {
        return new HttpSmsSender(new SmsProperties(
                false, url(), token, "FAQ", "TPL-1", Duration.ofSeconds(3), false, "code", "0"));
    }

    private String url() {
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/sms";
    }
}
