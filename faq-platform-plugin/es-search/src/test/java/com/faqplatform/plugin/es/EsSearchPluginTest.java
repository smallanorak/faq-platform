package com.faqplatform.plugin.es;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.faqplatform.core.exception.PluginException;
import com.faqplatform.core.model.FaqDoc;
import com.faqplatform.core.model.FaqHit;
import com.faqplatform.core.model.SearchRequest;
import com.faqplatform.core.repository.FaqStore;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 用 JDK 自带的 {@link HttpServer} 冒充 ES，验证「请求长什么样」而不依赖真实 ES 实例。
 * <p>没有引入 WireMock 之类的桩框架：本模块只发 6 种请求，一个 40 行的 handler 就够，
 * 少一个只在测试期存在的依赖。</p>
 */
class EsSearchPluginTest {

    private HttpServer server;
    private final List<String> requests = new CopyOnWriteArrayList<>();
    private volatile String searchResponse = "{\"hits\":{\"hits\":[]}}";
    private volatile int searchStatus = 200;
    private volatile long indexCount = 3L;

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", this::handle);
        server.start();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    private void handle(HttpExchange exchange) throws IOException {
        String method = exchange.getRequestMethod();
        String path = exchange.getRequestURI().getPath();
        String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        requests.add(method + " " + path + (body.isEmpty() ? "" : " " + body));

        int status = 200;
        String response = "{}";
        if ("HEAD".equals(method)) {
            status = 404;
            response = "";
        } else if ("PUT".equals(method) && path.matches("/faq-t\\d+")) {
            response = "{\"acknowledged\":true}";
        } else if ("GET".equals(method) && path.endsWith("/_count")) {
            response = "{\"count\":" + indexCount + "}";
        } else if ("POST".equals(method) && path.endsWith("/_search")) {
            status = searchStatus;
            response = searchResponse;
        } else if ("POST".equals(method) && path.equals("/_bulk")) {
            response = "{\"errors\":false,\"items\":[]}";
        } else if ("PUT".equals(method) && path.contains("/_doc/")) {
            response = "{\"result\":\"created\"}";
        } else if ("DELETE".equals(method) && path.contains("/_doc/")) {
            status = 404;
            response = "{\"result\":\"not_found\"}";
        } else if ("GET".equals(method) && "/".equals(path)) {
            response = "{\"version\":{\"number\":\"8.13.0\"}}";
        }

        exchange.getResponseHeaders().add("Content-Type", "application/json");
        byte[] bytes = response.getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            if (bytes.length > 0) {
                out.write(bytes);
            }
        }
    }

    private EsClient client() {
        return new EsClient("http://127.0.0.1:" + server.getAddress().getPort(), "faq", null, null, 3000);
    }

    private SearchRequest request(String question) {
        return new SearchRequest(1L, question, 5, 0.2D, null, "trace-1");
    }

    private FaqStore store(List<FaqDoc> docs) {
        return new FaqStore() {
            @Override
            public List<FaqDoc> listPublished(Long tenantId) {
                return docs;
            }

            @Override
            public Optional<FaqDoc> findById(Long tenantId, Long faqId) {
                return docs.stream().filter(doc -> doc.id().equals(faqId)).findFirst();
            }

            @Override
            public long countByTenant(Long tenantId) {
                return docs.size();
            }
        };
    }

    private FaqDoc doc(long id, String question, String answer) {
        return new FaqDoc(
                id,
                1L,
                question,
                answer,
                FaqDoc.AnswerType.TEXT,
                null,
                List.of(),
                List.of("重置密码"),
                10,
                FaqDoc.Status.PUBLISHED);
    }

    @Test
    @DisplayName("检索结果按 BM25 分数归一化，低于阈值的候选被丢弃")
    void searchNormalizesScoreAndDropsLowHits() {
        searchResponse =
                """
                {"hits":{"hits":[
                  {"_score":3.0,"_source":{"faqId":7,"question":"怎么重置密码","answer":"请走自助重置"}},
                  {"_score":0.1,"_source":{"faqId":8,"question":"无关问题","answer":"无关答案"}}
                ]}}""";

        List<FaqHit> hits = new EsSearchPlugin(client(), store(List.of()), 0.2D, 500).search(request("怎么重置密码"));

        assertEquals(1, hits.size());
        assertEquals(7L, hits.get(0).faqId());
        assertEquals("es", hits.get(0).matchedBy());
        assertEquals(0.75D, hits.get(0).score(), 0.001D);
    }

    @Test
    @DisplayName("索引为空时按租户全量导入，且只导入一次")
    void bootstrapsOnlyOnce() {
        indexCount = 0L;
        FaqDoc first = doc(1L, "怎么重置密码", "请走自助重置");
        EsSearchPlugin plugin = new EsSearchPlugin(client(), store(List.of(first)), 0.2D, 500);

        plugin.search(request("怎么重置密码"));
        plugin.search(request("怎么重置密码"));

        long bulkCalls =
                requests.stream().filter(r -> r.startsWith("POST /_bulk")).count();
        long countCalls = requests.stream().filter(r -> r.contains("/_count")).count();
        assertEquals(1, bulkCalls, "全量导入不应重复");
        assertEquals(1, countCalls, "就绪后不应每次查询都数条数");
    }

    @Test
    @DisplayName("检索与写入都落在 t{tenantId} 索引，不会串租户")
    void usesTenantScopedIndex() {
        new EsSearchPlugin(client(), store(List.of()), 0.2D, 500)
                .search(new SearchRequest(9L, "问题", 5, 0.2D, null, "t"));

        assertTrue(requests.stream().anyMatch(r -> r.contains("/faq-t9/")), "请求应指向 faq-t9，实际：" + requests);
        assertFalse(requests.stream().anyMatch(r -> r.contains("/faq-t1/")), "不应出现其它租户的索引");
    }

    @Test
    @DisplayName("删除不存在的文档视为成功")
    void deleteMissingDocumentIsNotAnError() {
        assertDoesNotThrowQuietly(() -> client().deleteDoc(1L, 999L));
    }

    @Test
    @DisplayName("ES 返回 5xx 时抛出插件异常，并在冷却期内不再被选中")
    void failureOpensCooldown() {
        searchStatus = 503;
        searchResponse = "{\"error\":\"unavailable\"}";
        EsSearchPlugin plugin = new EsSearchPlugin(client(), store(List.of()), 0.2D, 500);

        assertThrows(PluginException.class, () -> plugin.search(request("问题")));
        assertFalse(plugin.supports(request("问题")), "冷却期内应让位给其它插件");
    }

    @Test
    @DisplayName("批量导入使用 _bulk 的 NDJSON 格式，元数据与文档成对出现")
    void bulkWritesNdjson() throws Exception {
        EsClient client = client();
        FaqDoc first = doc(1L, "问题一", "答案一");
        FaqDoc second = doc(2L, "问题二", "答案二");

        int indexed = client.bulk(1L, List.of(first, second), 500);

        assertEquals(2, indexed);
        String bulk = requests.stream()
                .filter(r -> r.startsWith("POST /_bulk"))
                .findFirst()
                .orElseThrow();
        String ndjson = bulk.substring("POST /_bulk ".length());
        String[] lines = ndjson.split("\n");
        assertEquals(4, lines.length, "两条文档应是 4 行 NDJSON");
        assertTrue(lines[0].contains("\"_index\":\"faq-t1\""));
        assertTrue(lines[1].contains("\"faqId\":1"));
    }

    @Test
    @DisplayName("分数归一化：0 分仍是 0，单调压缩到 (0,1)")
    void normalizeKeepsOrder() {
        assertEquals(0D, EsClient.normalize(0D), 0.0001D);
        assertEquals(0.5D, EsClient.normalize(1D), 0.0001D);
        assertEquals(0.9D, EsClient.normalize(9D), 0.0001D);
        assertTrue(EsClient.normalize(2D) < EsClient.normalize(5D));
    }

    @Test
    @DisplayName("ping 在集群根路径返回 200 时为真")
    void pingReportsHealthy() {
        assertTrue(client().ping());
        assertNotNull(client().indexName(3L));
        assertEquals("faq-t3", client().indexName(3L));
    }

    private void assertDoesNotThrowQuietly(ThrowingCall call) {
        try {
            call.run();
        } catch (Exception ex) {
            throw new AssertionError("不应抛出异常", ex);
        }
    }

    @FunctionalInterface
    private interface ThrowingCall {
        void run() throws Exception;
    }
}
