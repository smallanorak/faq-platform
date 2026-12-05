package com.faqplatform.plugin.rerank.openai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.faqplatform.core.model.FaqHit;
import com.faqplatform.core.model.SearchRequest;
import com.sun.net.httpserver.HttpServer;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * 重排插件：余弦相似度排序、端点拼接、空候选降级。
 */
class OpenAiRerankPluginTest {

    private HttpServer server;

    @AfterEach
    void stop() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    void reranksByCosineSimilarity() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/embeddings", exchange -> {
            String body = "{\"data\":["
                    + "{\"embedding\":[1,0,0]},"
                    + "{\"embedding\":[0,1,0]},"
                    + "{\"embedding\":[1,0,0]}]}";
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, bytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        });
        server.start();
        OpenAiRerankPlugin plugin = new OpenAiRerankPlugin(new OpenAiRerankProperties(
                true,
                "http://127.0.0.1:" + server.getAddress().getPort() + "/v1",
                "k",
                "m",
                5000));

        List<FaqHit> hits = List.of(
                new FaqHit(1L, "问题A", "答案A", 0.9, "question"),
                new FaqHit(2L, "问题B", "答案B", 0.8, "question"));
        List<FaqHit> reranked =
                plugin.rerank(new SearchRequest(1L, "query", 2, 0.35, null, "t"), hits);

        assertEquals(2, reranked.size());
        assertEquals(2L, reranked.get(0).faqId(), "与 query 更相似的问题应排前面");
        assertEquals(1.0, reranked.get(0).score(), 0.001);
        assertEquals(0.0, reranked.get(1).score(), 0.001);
    }

    @Test
    void resolvesEndpointVariants() {
        assertEquals("https://api.openai.com/v1/embeddings", OpenAiRerankPlugin.resolveEndpoint("https://api.openai.com/v1"));
        assertEquals(
                "https://api.openai.com/v1/embeddings",
                OpenAiRerankPlugin.resolveEndpoint("https://api.openai.com/v1/"));
        assertEquals(
                "https://api.openai.com/v1/embeddings",
                OpenAiRerankPlugin.resolveEndpoint("https://api.openai.com/v1/embeddings"));
    }

    @Test
    void cosineAndRoundBehave() {
        assertEquals(1.0, OpenAiRerankPlugin.cosine(new float[] {1, 2}, new float[] {1, 2}), 0.0001);
        assertEquals(0.0, OpenAiRerankPlugin.cosine(new float[] {1, 0}, new float[] {0, 1}), 0.0001);
        assertEquals(0.0, OpenAiRerankPlugin.cosine(new float[] {}, new float[] {1}), 0.0001);
        assertEquals(0.5, OpenAiRerankPlugin.round(0.5004), 0.001);
    }

    @Test
    void emptyHitsReturnEmpty() {
        OpenAiRerankPlugin plugin =
                new OpenAiRerankPlugin(new OpenAiRerankProperties(true, "https://api.openai.com/v1", "", "m", 5000));
        assertTrue(plugin.rerank(new SearchRequest(1L, "q", 2, 0.35, null, "t"), List.of())
                .isEmpty());
    }
}
