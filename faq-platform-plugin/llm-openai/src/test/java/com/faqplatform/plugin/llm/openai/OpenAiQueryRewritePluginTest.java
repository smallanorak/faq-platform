package com.faqplatform.plugin.llm.openai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.faqplatform.core.model.LlmTurn;
import com.sun.net.httpserver.HttpServer;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * 多轮改写插件：改写调用、端点拼接、非 200 降级。
 */
class OpenAiQueryRewritePluginTest {

    private HttpServer server;

    @AfterEach
    void stop() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    void rewritesQuestionFromHistory() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            String body = "{\"choices\":[{\"message\":{\"content\":\" 如何申请退款 \"}}]}";
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, bytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        });
        server.start();
        OpenAiQueryRewritePlugin plugin = new OpenAiQueryRewritePlugin(properties());

        String rewritten = plugin.rewrite(1L, "那退款呢", List.of(new LlmTurn("怎么退货", "在订单页提交退货申请")));

        assertEquals("如何申请退款", rewritten);
    }

    @Test
    void resolvesEndpointVariants() {
        assertEquals(
                "https://api.openai.com/v1/chat/completions",
                OpenAiQueryRewritePlugin.resolveEndpoint("https://api.openai.com/v1"));
        assertEquals(
                "https://api.openai.com/v1/chat/completions",
                OpenAiQueryRewritePlugin.resolveEndpoint("https://api.openai.com/v1/chat/completions"));
    }

    @Test
    void non200ThrowsForPipelineToFallback() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            byte[] body = "{\"error\":\"bad\"}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(500, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        });
        server.start();
        OpenAiQueryRewritePlugin plugin = new OpenAiQueryRewritePlugin(properties());

        IllegalStateException ex = assertThrows(IllegalStateException.class, () -> plugin.rewrite(1L, "hi", List.of()));
        assertTrue(ex.getMessage().contains("500"));
    }

    private OpenAiLlmProperties properties() {
        return new OpenAiLlmProperties(
                true,
                "http://127.0.0.1:" + server.getAddress().getPort() + "/v1",
                "k",
                "m",
                5000,
                512,
                0.2,
                "p",
                3,
                600,
                200,
                true,
                3000,
                List.of());
    }
}
