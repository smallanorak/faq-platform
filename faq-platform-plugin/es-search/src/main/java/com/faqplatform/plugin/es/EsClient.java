package com.faqplatform.plugin.es;

import com.faqplatform.core.model.FaqDoc;
import com.faqplatform.core.model.FaqHit;
import com.faqplatform.core.model.SearchRequest;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

/**
 * Elasticsearch REST 客户端，只覆盖本插件用到的 6 个接口。
 *
 * <p>没有引入官方 {@code elasticsearch-java} 客户端：它为 8.x 带来了十多个传递依赖，
 * 而这个插件只需要「建索引 / 写文档 / 删文档 / 批量 / 检索 / 数条数」。
 * 用 JDK 自带的 {@link HttpClient} 直连，依赖面为零，代价是放弃客户端的连接池调优与
 * 节点发现——单节点或挂在负载均衡后面的集群足够用，多节点自动发现不在本项目范围内。</p>
 *
 * <p>索引名按 {@code 前缀-t租户ID} 生成，租户隔离靠索引名而不是查询时的字段过滤：
 * 后者一旦漏写 {@code term tenantId} 就是跨租户泄露，前者从命名上就不可能查错。</p>
 */
public class EsClient {

    private static final ObjectMapper JSON = new ObjectMapper();

    private final HttpClient http;
    private final String baseUri;
    private final String indexPrefix;
    private final String authorization;
    private final Duration timeout;

    public EsClient(String uri, String indexPrefix, String username, String password, int timeoutMs) {
        this.baseUri = uri.endsWith("/") ? uri.substring(0, uri.length() - 1) : uri;
        this.indexPrefix = indexPrefix;
        this.authorization = username == null || username.isBlank()
                ? null
                : "Basic "
                        + Base64.getEncoder()
                                .encodeToString((username + ":" + (password == null ? "" : password))
                                        .getBytes(StandardCharsets.UTF_8));
        this.timeout = Duration.ofMillis(timeoutMs);
        this.http = HttpClient.newBuilder()
                .connectTimeout(timeout)
                .version(HttpClient.Version.HTTP_1_1)
                .build();
    }

    public String indexName(Long tenantId) {
        return indexPrefix + "-t" + tenantId;
    }

    /** 索引不存在则按固定 mapping 创建；已存在直接返回。 */
    public void ensureIndex(Long tenantId) throws IOException, InterruptedException {
        String index = indexName(tenantId);
        HttpResponse<String> head = send("HEAD", "/" + index, null);
        if (head.statusCode() == 200) {
            return;
        }
        if (head.statusCode() != 404) {
            throw new IOException("检查索引 " + index + " 失败，HTTP " + head.statusCode());
        }
        ObjectNode body = JSON.createObjectNode();
        ObjectNode properties = body.putObject("mappings").putObject("properties");
        properties.putObject("faqId").put("type", "long");
        properties.putObject("question").put("type", "text");
        properties.putObject("synonyms").put("type", "text");
        properties.putObject("answer").put("type", "text");
        properties.putObject("categoryId").put("type", "long");
        properties.putObject("weight").put("type", "integer");
        properties.putObject("status").put("type", "keyword");
        HttpResponse<String> created = send("PUT", "/" + index, JSON.writeValueAsString(body));
        if (created.statusCode() >= 300) {
            throw new IOException("创建索引 " + index + " 失败：" + created.body());
        }
    }

    /** 索引内文档数；索引不存在返回 0。 */
    public long count(Long tenantId) throws IOException, InterruptedException {
        HttpResponse<String> response = send("GET", "/" + indexName(tenantId) + "/_count", null);
        if (response.statusCode() == 404) {
            return 0;
        }
        if (response.statusCode() >= 300) {
            throw new IOException("查询索引条数失败：" + response.body());
        }
        return JSON.readTree(response.body()).path("count").asLong();
    }

    public void indexDoc(Long tenantId, FaqDoc doc) throws IOException, InterruptedException {
        HttpResponse<String> response =
                send("PUT", "/" + indexName(tenantId) + "/_doc/" + doc.id(), JSON.writeValueAsString(toDocument(doc)));
        if (response.statusCode() >= 300) {
            throw new IOException("写入文档 " + doc.id() + " 失败：" + response.body());
        }
    }

    /** 文档不存在按成功处理：索引比库「少一条」是可恢复的，比抛异常打断业务事务好。 */
    public void deleteDoc(Long tenantId, Long faqId) throws IOException, InterruptedException {
        HttpResponse<String> response = send("DELETE", "/" + indexName(tenantId) + "/_doc/" + faqId, null);
        if (response.statusCode() == 404) {
            return;
        }
        if (response.statusCode() >= 300) {
            throw new IOException("删除文档 " + faqId + " 失败：" + response.body());
        }
    }

    /**
     * 批量写入。返回实际提交的条数。
     * <p>ES 的 {@code _bulk} 即使单条失败整体也返回 200，必须读响应体里的 {@code errors}，
     * 否则「导入成功」只是 HTTP 成功。</p>
     */
    public int bulk(Long tenantId, List<FaqDoc> docs, int batchSize) throws IOException, InterruptedException {
        if (docs.isEmpty()) {
            return 0;
        }
        String index = indexName(tenantId);
        int indexed = 0;
        for (int from = 0; from < docs.size(); from += batchSize) {
            List<FaqDoc> batch = docs.subList(from, Math.min(from + batchSize, docs.size()));
            StringBuilder ndjson = new StringBuilder(batch.size() * 256);
            for (FaqDoc doc : batch) {
                ObjectNode meta = JSON.createObjectNode();
                meta.putObject("index").put("_index", index).put("_id", doc.id());
                ndjson.append(JSON.writeValueAsString(meta)).append('\n');
                ndjson.append(JSON.writeValueAsString(toDocument(doc))).append('\n');
            }
            HttpResponse<String> response = send("POST", "/_bulk", ndjson.toString());
            if (response.statusCode() >= 300) {
                throw new IOException("批量写入失败：" + response.body());
            }
            JsonNode root = JSON.readTree(response.body());
            if (root.path("errors").asBoolean(false)) {
                throw new IOException("批量写入部分失败：" + root.path("items"));
            }
            indexed += batch.size();
        }
        return indexed;
    }

    /**
     * 检索。question 权重 3、同义问法 2、答案 1；只查已发布且同租户索引内的文档。
     */
    public List<FaqHit> search(Long tenantId, SearchRequest request, double minScore)
            throws IOException, InterruptedException {
        ObjectNode body = JSON.createObjectNode();
        body.put("size", Math.max(1, request.topK()));
        body.put("track_total_hits", false);
        body.putArray("_source").add("faqId").add("question").add("answer");

        ObjectNode bool = body.putObject("query").putObject("bool");
        ArrayNode should = bool.putArray("should");
        should.add(match("question", request.question(), 3.0));
        should.add(match("synonyms", request.question(), 2.0));
        should.add(match("answer", request.question(), 1.0));
        bool.put("minimum_should_match", 1);
        ArrayNode filter = bool.putArray("filter");
        filter.add(term("status", "PUBLISHED"));
        if (request.categoryId() != null) {
            filter.add(term("categoryId", request.categoryId()));
        }

        HttpResponse<String> response =
                send("POST", "/" + indexName(tenantId) + "/_search", JSON.writeValueAsString(body));
        if (response.statusCode() == 404) {
            return List.of();
        }
        if (response.statusCode() >= 300) {
            throw new IOException("检索失败：" + response.body());
        }

        List<FaqHit> hits = new ArrayList<>();
        for (JsonNode hit : JSON.readTree(response.body()).path("hits").path("hits")) {
            JsonNode source = hit.path("_source");
            double raw = hit.path("_score").asDouble(0D);
            double normalized = normalize(raw);
            if (normalized < minScore) {
                continue;
            }
            hits.add(new FaqHit(
                    source.path("faqId").asLong(),
                    source.path("question").asText(),
                    source.path("answer").asText(),
                    normalized,
                    "es"));
        }
        return hits;
    }

    /**
     * BM25 分数无上界（同样一条问题可能因为字段长度得到 12 分或 3 分），
     * 而本项目的 {@link FaqHit#score()} 约定是 [0,1]。用 {@code x/(x+1)} 做单调压缩：
     * 不引入可调参数，且 0 分仍然是 0 分，排序关系不变。
     */
    static double normalize(double raw) {
        if (raw <= 0D) {
            return 0D;
        }
        double normalized = raw / (raw + 1.0D);
        return Math.round(normalized * 1000D) / 1000D;
    }

    /** 连通性探测：集群根路径返回 200 即视为可用。 */
    public boolean ping() {
        try {
            return send("GET", "/", null).statusCode() == 200;
        } catch (IOException | InterruptedException ex) {
            if (ex instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            return false;
        }
    }

    private ObjectNode toDocument(FaqDoc doc) {
        ObjectNode node = JSON.createObjectNode();
        node.put("faqId", doc.id());
        node.put("question", doc.question());
        node.put("answer", doc.answer());
        node.put("synonyms", String.join(" ", doc.synonyms()));
        if (doc.categoryId() != null) {
            node.put("categoryId", doc.categoryId());
        }
        node.put("weight", doc.weight());
        node.put("status", doc.status().name());
        return node;
    }

    private ObjectNode match(String field, String query, double boost) {
        ObjectNode node = JSON.createObjectNode();
        ObjectNode condition = node.putObject("match").putObject(field);
        condition.put("query", query);
        condition.put("boost", boost);
        return node;
    }

    private ObjectNode term(String field, Object value) {
        ObjectNode node = JSON.createObjectNode();
        ObjectNode condition = node.putObject("term");
        if (value instanceof Number number) {
            condition.put(field, number.longValue());
        } else {
            condition.put(field, String.valueOf(value));
        }
        return node;
    }

    private HttpResponse<String> send(String method, String path, String body)
            throws IOException, InterruptedException {
        HttpRequest.Builder builder =
                HttpRequest.newBuilder(URI.create(baseUri + path)).timeout(timeout);
        if (authorization != null) {
            builder.header("Authorization", authorization);
        }
        if (body != null) {
            builder.header("Content-Type", "application/json");
        }
        builder.method(
                method,
                body == null
                        ? HttpRequest.BodyPublishers.noBody()
                        : HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }
}
