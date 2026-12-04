package com.faqplatform.client;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Queue;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * 测试用的假服务端：记录收到的每个请求，并按队列返回预设响应。
 *
 * <p>用真实 HTTP 而不是 mock 掉 {@code HttpClient}，才能验证到签名串、
 * 头名称、重试次数这些「只有真发一次才看得见」的东西。</p>
 */
final class MockFaqServer implements AutoCloseable {

    /** 服务端收到的一次请求。 */
    record Recorded(String method, String path, Map<String, String> headers, String body) {

        /** 头名按小写存取，避免大小写差异导致断言飘。 */
        String header(String name) {
            return headers.get(name.toLowerCase(Locale.ROOT));
        }
    }

    record Reply(int status, String body) {
    }

    private final HttpServer server;
    private final List<Recorded> requests = new CopyOnWriteArrayList<>();
    private final Queue<Reply> replies = new ConcurrentLinkedQueue<>();
    private Reply fallbackReply;

    MockFaqServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", this::handle);
        server.start();
    }

    /** 排一个一次性响应，先进先出。 */
    void enqueue(int status, String body) {
        replies.add(new Reply(status, body));
    }

    /** 队列空了之后一直用这个响应。 */
    void always(int status, String body) {
        this.fallbackReply = new Reply(status, body);
    }

    List<Recorded> requests() {
        return List.copyOf(requests);
    }

    String baseUrl() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    private void handle(HttpExchange exchange) throws IOException {
        String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        Map<String, String> headers = new TreeMap<>();
        exchange.getRequestHeaders().forEach((k, v) -> headers.put(k.toLowerCase(Locale.ROOT), v.get(0)));
        requests.add(new Recorded(exchange.getRequestMethod(), exchange.getRequestURI().getPath(), headers, body));

        Reply reply = replies.poll();
        if (reply == null) {
            reply = fallbackReply;
        }
        if (reply == null) {
            reply = new Reply(500, "{\"code\":\"SYS500\",\"message\":\"测试没排队响应\"}");
        }

        byte[] out = reply.body().getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json; charset=utf-8");
        exchange.sendResponseHeaders(reply.status(), out.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(out);
        }
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
