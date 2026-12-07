package com.faqplatform.billing.payment;

import com.faqplatform.billing.service.PaymentChannelConfigService;
import com.faqplatform.core.spi.PaymentGateway;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ThreadLocalRandom;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 微信支付 v3 Native 通道：下单拿二维码、查单、回调验签解密。
 *
 * <p>商户号、AppId、证书序列号、私钥/平台证书路径、APIv3 密钥全部来自
 * {@code payment_channel_config}；一行没启用或证书缺文件时 {@link #available()} 为 false。
 * 沙箱与生产只是 {@code gateway_url} 不同，代码不区分。</p>
 *
 * <p>签名串：{@code METHOD\nURL\ntimestamp\nnonce\nbody\n}；回调验签用平台证书公钥，
 * 业务数据用 APIv3 密钥做 AES-256-GCM 解密。</p>
 */
public class WeChatPaymentGateway implements PaymentGateway {

    private static final Logger log = LoggerFactory.getLogger(WeChatPaymentGateway.class);

    private static final String DEFAULT_GATEWAY = "https://api.mch.weixin.qq.com";

    private static final String CHANNEL = "WECHAT";

    private final PaymentChannelConfigService configs;
    private final ObjectMapper mapper = new ObjectMapper();
    private final HttpClient http =
            HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    public WeChatPaymentGateway(PaymentChannelConfigService configs) {
        this.configs = configs;
    }

    @Override
    public String channel() {
        return CHANNEL;
    }

    @Override
    public boolean available() {
        return config().filter(c -> c.appId() != null && c.serialNo() != null && c.apiKey() != null && c.hasKeys())
                .isPresent();
    }

    @Override
    public CreateResult create(CreateRequest request) {
        PaymentChannelConfigService.ChannelConfig cfg = require();
        String notifyUrl =
                request.notifyUrl() == null || request.notifyUrl().isBlank() ? cfg.notifyUrl() : request.notifyUrl();
        if (notifyUrl == null || notifyUrl.isBlank()) {
            throw new IllegalStateException("微信支付缺少 notify_url，请在通道配置或 pay-base-url 中补齐");
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("appid", cfg.appId());
        body.put("mchid", cfg.merchantId());
        body.put("description", truncate(request.subject(), 120));
        body.put("out_trade_no", request.outTradeNo());
        body.put("notify_url", notifyUrl);
        body.put("amount", Map.of("total", request.amountCent(), "currency", "CNY"));
        JsonNode node = call("POST", "/v3/pay/transactions/native", write(body), cfg);
        String codeUrl = node.path("code_url").asText(null);
        if (codeUrl == null || codeUrl.isBlank()) {
            throw new IllegalStateException("微信下单未返回 code_url");
        }
        return new CreateResult(codeUrl, null);
    }

    @Override
    public QueryResult query(String outTradeNo) {
        PaymentChannelConfigService.ChannelConfig cfg = require();
        JsonNode node =
                call("GET", "/v3/pay/transactions/out-trade-no/" + outTradeNo + "?mchid=" + cfg.merchantId(), "", cfg);
        String state = node.path("trade_state").asText("UNKNOWN");
        long paidCent = node.path("amount").path("total").asLong(0L);
        String tradeNo = node.path("transaction_id").asText(null);
        if ("SUCCESS".equals(state)) {
            return new QueryResult("PAID", tradeNo, paidCent, "微信支付成功");
        }
        if ("CLOSED".equals(state) || "REVOKED".equals(state) || "PAYERROR".equals(state)) {
            return new QueryResult("CLOSED", tradeNo, paidCent, state);
        }
        return new QueryResult("PENDING", tradeNo, paidCent, state);
    }

    @Override
    public boolean close(String outTradeNo) {
        PaymentChannelConfigService.ChannelConfig cfg = require();
        Map<String, Object> body = Map.of("mchid", cfg.merchantId());
        int status = callStatus("POST", "/v3/pay/transactions/out-trade-no/" + outTradeNo + "/close", write(body), cfg);
        // 204 表示关闭成功；404 表示渠道侧已不存在，按已关闭处理，保证任务幂等。
        return status == 204 || status == 200 || status == 404;
    }

    @Override
    public RefundResult refund(RefundRequest request) {
        PaymentChannelConfigService.ChannelConfig cfg = require();
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("out_trade_no", request.outTradeNo());
        body.put("out_refund_no", request.outRefundNo());
        if (request.reason() != null && !request.reason().isBlank()) {
            body.put("reason", truncate(request.reason(), 80));
        }
        body.put(
                "amount",
                Map.of(
                        "refund", request.amountCent(),
                        "total", request.totalCent(),
                        "currency", "CNY"));
        JsonNode node = call("POST", "/v3/refund/domestic/refunds", write(body), cfg);
        String status = node.path("status").asText("");
        String refundId = node.path("refund_id").asText(null);
        if ("SUCCESS".equals(status) || "PROCESSING".equals(status)) {
            return new RefundResult(true, refundId, status);
        }
        return new RefundResult(
                false,
                refundId,
                "微信退款未受理：" + status + " " + node.path("message").asText(""));
    }

    @Override
    public RefundQueryResult queryRefund(RefundQueryRequest request) {
        PaymentChannelConfigService.ChannelConfig cfg = require();
        try {
            JsonNode node = call("GET", "/v3/refund/domestic/refunds/" + request.outRefundNo(), "", cfg);
            String status = node.path("status").asText("UNKNOWN");
            String refundId = node.path("refund_id").asText(null);
            if ("SUCCESS".equals(status)) {
                return new RefundQueryResult("SUCCESS", refundId, status);
            }
            if ("PROCESSING".equals(status)) {
                return new RefundQueryResult("PENDING", refundId, status);
            }
            if ("CLOSED".equals(status)) {
                return new RefundQueryResult("FAILED", refundId, "微信退款状态：CLOSED");
            }
            if ("ABNORMAL".equals(status)) {
                // 异常退款可能已部分出款，不能自动释放预留，交给人工复核。
                return new RefundQueryResult("UNKNOWN", refundId, "微信退款状态异常，需人工复核");
            }
            return new RefundQueryResult("UNKNOWN", refundId, "微信退款状态：" + status);
        } catch (RuntimeException ex) {
            log.warn("查询微信退款 {} 失败：{}", request.outRefundNo(), ex.getMessage());
            return new RefundQueryResult("UNKNOWN", null, ex.getMessage());
        }
    }

    @Override
    public NotifyResult verifyNotify(Map<String, String> headers, String body) {
        Optional<PaymentChannelConfigService.ChannelConfig> found = config();
        if (found.isEmpty()) {
            return new NotifyResult(false, false, null, null, 0L, "微信通道未启用");
        }
        PaymentChannelConfigService.ChannelConfig cfg = found.get();
        String timestamp = headers.get("wechatpay-timestamp");
        String nonce = headers.get("wechatpay-nonce");
        String signature = headers.get("wechatpay-signature");
        if (timestamp == null || nonce == null || signature == null) {
            return new NotifyResult(false, false, null, null, 0L, "缺少微信签名头");
        }
        try {
            PublicKey platformKey = ChannelCrypto.readPublicKey(cfg.platformCertPath());
            String signed = timestamp + "\n" + nonce + "\n" + (body == null ? "" : body) + "\n";
            if (!ChannelCrypto.verify(signed, signature, platformKey)) {
                return new NotifyResult(false, false, null, null, 0L, "微信回调验签失败");
            }
            JsonNode root = mapper.readTree(body == null ? "{}" : body);
            String eventType = root.path("event_type").asText("");
            JsonNode resource = root.path("resource");
            String plain = ChannelCrypto.decryptGcm(
                    cfg.apiKey(),
                    resource.path("nonce").asText(),
                    resource.path("associated_data").asText(""),
                    resource.path("ciphertext").asText());
            JsonNode trade = mapper.readTree(plain);
            String outTradeNo = trade.path("out_trade_no").asText(null);
            String tradeNo = trade.path("transaction_id").asText(null);
            long cents = trade.path("amount").path("total").asLong(0L);
            String state = trade.path("trade_state").asText("");
            boolean paid = "TRANSACTION.SUCCESS".equals(eventType) || "SUCCESS".equals(state);
            return new NotifyResult(true, paid, outTradeNo, tradeNo, cents, eventType);
        } catch (Exception e) {
            log.warn("微信回调解析失败：{}", e.getMessage());
            return new NotifyResult(false, false, null, null, 0L, "微信回调解析失败");
        }
    }

    private int callStatus(
            String method, String pathAndQuery, String body, PaymentChannelConfigService.ChannelConfig cfg) {
        try {
            String gateway = cfg.gatewayUrl() == null || cfg.gatewayUrl().isBlank()
                    ? DEFAULT_GATEWAY
                    : trimSlash(cfg.gatewayUrl());
            String timestamp = String.valueOf(Instant.now().getEpochSecond());
            String nonce = nonce();
            PrivateKey key = ChannelCrypto.readPrivateKey(cfg.privateKeyPath());
            String message = method + "\n" + pathAndQuery + "\n" + timestamp + "\n" + nonce + "\n" + body + "\n";
            String signature = ChannelCrypto.sign(message, key);
            String authorization = "WECHATPAY2-SHA256-RSA2048 mchid=\"" + cfg.merchantId() + "\",nonce_str=\"" + nonce
                    + "\",signature=\"" + signature + "\",timestamp=\"" + timestamp + "\",serial_no=\"" + cfg.serialNo()
                    + "\"";
            HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(gateway + pathAndQuery))
                    .timeout(Duration.ofSeconds(10))
                    .header("Authorization", authorization)
                    .header("Accept", "application/json")
                    .header("Content-Type", "application/json");
            if ("POST".equals(method)) {
                builder.POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
            } else {
                builder.GET();
            }
            HttpResponse<String> response =
                    http.send(builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() >= 500) {
                throw new IllegalStateException(
                        "微信接口返回 " + response.statusCode() + "：" + truncate(response.body(), 300));
            }
            return response.statusCode();
        } catch (IllegalStateException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("调用微信支付失败：" + e.getMessage(), e);
        }
    }

    private JsonNode call(
            String method, String pathAndQuery, String body, PaymentChannelConfigService.ChannelConfig cfg) {
        try {
            String gateway = cfg.gatewayUrl() == null || cfg.gatewayUrl().isBlank()
                    ? DEFAULT_GATEWAY
                    : trimSlash(cfg.gatewayUrl());
            String timestamp = String.valueOf(Instant.now().getEpochSecond());
            String nonce = nonce();
            PrivateKey key = ChannelCrypto.readPrivateKey(cfg.privateKeyPath());
            String message = method + "\n" + pathAndQuery + "\n" + timestamp + "\n" + nonce + "\n" + body + "\n";
            String signature = ChannelCrypto.sign(message, key);
            String authorization = "WECHATPAY2-SHA256-RSA2048 mchid=\"" + cfg.merchantId() + "\",nonce_str=\"" + nonce
                    + "\",signature=\"" + signature + "\",timestamp=\"" + timestamp + "\",serial_no=\"" + cfg.serialNo()
                    + "\"";

            HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(gateway + pathAndQuery))
                    .timeout(Duration.ofSeconds(10))
                    .header("Authorization", authorization)
                    .header("Accept", "application/json")
                    .header("Content-Type", "application/json");
            if ("POST".equals(method)) {
                builder.POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
            } else {
                builder.GET();
            }
            HttpResponse<String> response =
                    http.send(builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() >= 300) {
                throw new IllegalStateException(
                        "微信接口返回 " + response.statusCode() + "：" + truncate(response.body(), 300));
            }
            return mapper.readTree(response.body());
        } catch (IllegalStateException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("调用微信支付失败：" + e.getMessage(), e);
        }
    }

    private Optional<PaymentChannelConfigService.ChannelConfig> config() {
        try {
            return configs.resolve(CHANNEL, null);
        } catch (RuntimeException e) {
            log.warn("读取微信通道配置失败：{}", e.getMessage());
            return Optional.empty();
        }
    }

    private PaymentChannelConfigService.ChannelConfig require() {
        return config().orElseThrow(() -> new IllegalStateException("微信支付通道未配置或未启用"));
    }

    private String write(Object value) {
        try {
            return mapper.writeValueAsString(value);
        } catch (Exception e) {
            throw new IllegalStateException("微信请求体序列化失败", e);
        }
    }

    private static String nonce() {
        return Long.toHexString(ThreadLocalRandom.current().nextLong() & Long.MAX_VALUE);
    }

    private static String trimSlash(String value) {
        return value.replaceAll("/+$", "");
    }

    private static String truncate(String value, int max) {
        if (value == null) {
            return "";
        }
        return value.length() <= max ? value : value.substring(0, max);
    }
}
