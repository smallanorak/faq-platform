package com.faqplatform.plugin.llm.openai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.faqplatform.core.model.FaqHit;
import com.faqplatform.core.model.LlmCompletion;
import com.faqplatform.core.model.LlmRequest;
import com.faqplatform.core.model.LlmTurn;
import com.faqplatform.core.spi.TenantLlmConfigStore;
import com.fasterxml.jackson.databind.JsonNode;
import com.sun.net.httpserver.HttpServer;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

/**
 * 生成插件：SSE 增量解析、提示词构造、非 200 降级。
 */
class OpenAiLlmPluginTest {

    private HttpServer server;

    @AfterEach
    void stop() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    void streamsDeltasFromSse() throws Exception {
        String sse = "data: {\"choices\":[{\"delta\":{\"content\":\"你好\"}}]}\n\n"
                + "data: {\"choices\":[{\"delta\":{\"content\":\"，世界\"}}]}\n\n"
                + "data: {\"choices\":[{\"delta\":{}}]}\n\n"
                + "data: [DONE]\n\n";
        OpenAiLlmPlugin plugin = pluginWith(sse);

        List<String> deltas = new ArrayList<>();
        plugin.generateStream(request(), deltas::add);

        assertEquals(List.of("你好", "，世界"), deltas, "空 delta 应被忽略");
        assertEquals("你好，世界", plugin.generate(request()), "非流式调用应聚合同一段内容");
    }

    @Test
    void payloadCarriesContextAndHistory() throws Exception {
        OpenAiLlmPlugin plugin = pluginWith("data: [DONE]\n\n");
        LlmRequest request = new LlmRequest(
                "系统提示",
                1L,
                "那退款呢",
                List.of(new FaqHit(7L, "如何退款", "在订单页申请退款", 0.6, "question")),
                List.of(new LlmTurn("怎么退货", "在订单页提交退货申请")),
                256);

        JsonNode payload = plugin.buildPayload(request);

        assertEquals("test-model", payload.path("model").asText());
        assertTrue(payload.path("stream").asBoolean());
        assertTrue(payload.path("stream_options").path("include_usage").asBoolean(), "需要服务端回传用量");
        assertEquals(256, payload.path("max_tokens").asInt());
        JsonNode messages = payload.path("messages");
        assertEquals(4, messages.size(), "system + 一轮历史（user/assistant）+ 当前问题");
        String system = messages.get(0).path("content").asText();
        assertTrue(system.contains("系统提示"));
        assertTrue(system.contains("如何退款"), "候选问题应作为参考资料注入");
        assertEquals("怎么退货", messages.get(1).path("content").asText());
        assertEquals("那退款呢", messages.get(3).path("content").asText());
    }

    @Test
    void parsesUsageFromTrailingChunk() throws Exception {
        String sse = "data: {\"choices\":[{\"delta\":{\"content\":\"好的\"}}]}\n\n"
                + "data: {\"choices\":[],\"usage\":{\"prompt_tokens\":12,\"completion_tokens\":5}}\n\n"
                + "data: [DONE]\n\n";
        OpenAiLlmPlugin plugin = pluginWith(sse);

        LlmCompletion completion = plugin.complete(request(), null);

        assertEquals("好的", completion.text());
        assertTrue(completion.usage() != null && completion.usage().present(), "用量应被解析");
        assertEquals(12, completion.usage().promptTokens());
        assertEquals(5, completion.usage().completionTokens());
        assertEquals(17, completion.usage().total());
    }

    @Test
    void usageAbsentWhenServerDoesNotReportIt() throws Exception {
        OpenAiLlmPlugin plugin =
                pluginWith("data: {\"choices\":[{\"delta\":{\"content\":\"好\"}}]}\n\ndata: [DONE]\n\n");

        LlmCompletion completion = plugin.complete(request(), null);

        assertEquals("好", completion.text());
        assertNull(completion.usage());
    }

    @Test
    void non200ResponseThrowsForPipelineToFallback() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            byte[] body = "{\"error\":\"invalid api key\"}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(401, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        });
        server.start();
        OpenAiLlmPlugin plugin = new OpenAiLlmPlugin(properties(baseUrl()));

        IllegalStateException ex = assertThrows(IllegalStateException.class, () -> plugin.generate(request()));
        assertTrue(ex.getMessage().contains("401"));
    }

    @Test
    void nonStreamingJsonResponseIsAccepted() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            exchange.getRequestBody().readAllBytes();
            byte[] body = ("{\"choices\":[{\"message\":{\"content\":\"整段答案\"}}],"
                            + "\"usage\":{\"prompt_tokens\":7,\"completion_tokens\":3}}")
                    .getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        });
        server.start();
        OpenAiLlmPlugin plugin = new OpenAiLlmPlugin(properties(baseUrl()));

        LlmCompletion completion = plugin.complete(request(), null);

        assertEquals("整段答案", completion.text(), "兼容只回整段 JSON 的服务");
        assertTrue(completion.usage() != null && completion.usage().promptTokens() == 7);
    }

    @Test
    void tenantOverrideMakesPluginAvailableWhenPlatformDisabled() {
        TenantLlmConfigStore store = tenantId -> tenantId != null && tenantId == 9L
                ? java.util.Optional.of(
                        new TenantLlmConfigStore.LlmOverride("http://127.0.0.1:1/v1", "tenant-model", "tenant-key"))
                : java.util.Optional.empty();
        ObjectProvider<TenantLlmConfigStore> provider = org.mockito.Mockito.mock(ObjectProvider.class);
        org.mockito.Mockito.when(provider.getIfAvailable()).thenReturn(store);
        OpenAiLlmPlugin plugin = new OpenAiLlmPlugin(
                new OpenAiLlmProperties(
                        false,
                        "http://127.0.0.1:1/v1",
                        "",
                        "platform-model",
                        3000,
                        256,
                        0.2,
                        "默认提示",
                        3,
                        600,
                        200,
                        true,
                        3000),
                provider);

        assertTrue(plugin.availableFor(9L), "租户配了自有模型，平台开关关闭也应可用");
        assertTrue(plugin.tenantConfigured(9L));
        assertTrue(!plugin.availableFor(1L), "没有自有配置的租户仍走平台开关");
    }

    @Test
    void tenantOverrideRedirectsModelAndKey() throws Exception {
        List<String> seenAuth = new ArrayList<>();
        List<String> seenBody = new ArrayList<>();
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            seenAuth.add(exchange.getRequestHeaders().getFirst("Authorization"));
            seenBody.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] body = "data: [DONE]\n\n".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "text/event-stream");
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        });
        server.start();
        TenantLlmConfigStore store = tenantId -> tenantId != null && tenantId == 9L
                ? java.util.Optional.of(new TenantLlmConfigStore.LlmOverride(baseUrl(), "tenant-model", "tenant-key"))
                : java.util.Optional.empty();
        ObjectProvider<TenantLlmConfigStore> provider = org.mockito.Mockito.mock(ObjectProvider.class);
        org.mockito.Mockito.when(provider.getIfAvailable()).thenReturn(store);
        OpenAiLlmPlugin plugin = new OpenAiLlmPlugin(properties("http://127.0.0.1:1/v1"), provider);

        plugin.generate(new LlmRequest(null, 9L, "如何退款", List.of(), List.of(), 64));

        assertEquals("Bearer tenant-key", seenAuth.get(0));
        assertTrue(seenBody.get(0).contains("\"model\":\"tenant-model\""));
    }

    private OpenAiLlmPlugin pluginWith(String sse) throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            exchange.getRequestBody().readAllBytes();
            byte[] body = sse.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "text/event-stream");
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        });
        server.start();
        return new OpenAiLlmPlugin(properties(baseUrl()));
    }

    private String baseUrl() {
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/v1";
    }

    private OpenAiLlmProperties properties(String baseUrl) {
        return new OpenAiLlmProperties(
                true, baseUrl, "test-key", "test-model", 3000, 256, 0.2, "默认提示", 3, 600, 200, true, 3000);
    }

    private LlmRequest request() {
        return new LlmRequest(null, 1L, "如何退款", List.of(), List.of(), 128);
    }
}
