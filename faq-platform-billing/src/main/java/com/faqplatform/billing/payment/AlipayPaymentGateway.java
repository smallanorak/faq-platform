package com.faqplatform.billing.payment;

import com.faqplatform.billing.service.PaymentChannelConfigService;
import com.faqplatform.core.spi.PaymentGateway;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 支付宝电脑网站支付（RSA2）：下单拼跳转地址、查单、异步通知验签。
 *
 * <p>支付宝没有「收银台接口」概念，{@code alipay.trade.page.pay} 就是带签名的 GET 地址；
 * 回调是 form 表单，验签前先去掉 {@code sign}/{@code sign_type}，再按参数名排序拼串。</p>
 */
public class AlipayPaymentGateway implements PaymentGateway {

    private static final Logger log = LoggerFactory.getLogger(AlipayPaymentGateway.class);

    private static final String CHANNEL = "ALIPAY";

    private static final String DEFAULT_PROD = "https://openapi.alipay.com/gateway.do";

    private static final String DEFAULT_SANDBOX = "https://openapi-sandbox.dl.alipaydev.com/gateway.do";

    private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final PaymentChannelConfigService configs;
    private final ObjectMapper mapper = new ObjectMapper();
    private final HttpClient http =
            HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    public AlipayPaymentGateway(PaymentChannelConfigService configs) {
        this.configs = configs;
    }

    @Override
    public String channel() {
        return CHANNEL;
    }

    @Override
    public boolean available() {
        return config().filter(c -> c.appId() != null && c.hasKeys()).isPresent();
    }

    @Override
    public CreateResult create(CreateRequest request) {
        PaymentChannelConfigService.ChannelConfig cfg = require();
        String notifyUrl =
                request.notifyUrl() == null || request.notifyUrl().isBlank() ? cfg.notifyUrl() : request.notifyUrl();
        Map<String, String> params = common(cfg, "alipay.trade.page.pay");
        if (notifyUrl != null && !notifyUrl.isBlank()) {
            params.put("notify_url", notifyUrl);
        }
        params.put(
                "biz_content",
                write(Map.of(
                        "out_trade_no", request.outTradeNo(),
                        "total_amount", yuan(request.amountCent()),
                        "subject", truncate(request.subject(), 120),
                        "product_code", "FAST_INSTANT_TRADE_PAY")));
        PrivateKey key = ChannelCrypto.readPrivateKey(cfg.privateKeyPath());
        String sign = ChannelCrypto.sign(content(params), key);
        StringBuilder url = new StringBuilder(gateway(cfg)).append("?");
        url.append(params.entrySet().stream()
                .map(e -> encode(e.getKey()) + "=" + encode(e.getValue()))
                .collect(Collectors.joining("&")));
        url.append("&sign=").append(encode(sign));
        return new CreateResult(url.toString(), null);
    }

    @Override
    public QueryResult query(String outTradeNo) {
        PaymentChannelConfigService.ChannelConfig cfg = require();
        Map<String, String> params = common(cfg, "alipay.trade.query");
        params.put("biz_content", write(Map.of("out_trade_no", outTradeNo)));
        PrivateKey key = ChannelCrypto.readPrivateKey(cfg.privateKeyPath());
        params.put("sign", ChannelCrypto.sign(content(params), key));
        try {
            HttpRequest httpRequest = HttpRequest.newBuilder(URI.create(gateway(cfg)))
                    .timeout(Duration.ofSeconds(10))
                    .header("Content-Type", "application/x-www-form-urlencoded;charset=utf-8")
                    .POST(HttpRequest.BodyPublishers.ofString(form(params), StandardCharsets.UTF_8))
                    .build();
            HttpResponse<String> response =
                    http.send(httpRequest, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            JsonNode node = mapper.readTree(response.body()).path("alipay_trade_query_response");
            if (!"10000".equals(node.path("code").asText())) {
                return new QueryResult("UNKNOWN", null, 0L, node.path("sub_msg").asText("查单失败"));
            }
            String status = node.path("trade_status").asText("");
            String tradeNo = node.path("trade_no").asText(null);
            long cents = cents(node.path("total_amount").asText("0"));
            if ("TRADE_SUCCESS".equals(status) || "TRADE_FINISHED".equals(status)) {
                return new QueryResult("PAID", tradeNo, cents, status);
            }
            if ("TRADE_CLOSED".equals(status)) {
                return new QueryResult("CLOSED", tradeNo, cents, status);
            }
            return new QueryResult("PENDING", tradeNo, cents, status);
        } catch (Exception e) {
            throw new IllegalStateException("调用支付宝查单失败：" + e.getMessage(), e);
        }
    }

    @Override
    public boolean close(String outTradeNo) {
        PaymentChannelConfigService.ChannelConfig cfg = require();
        Map<String, String> params = common(cfg, "alipay.trade.close");
        params.put("biz_content", write(Map.of("out_trade_no", outTradeNo)));
        PrivateKey key = ChannelCrypto.readPrivateKey(cfg.privateKeyPath());
        params.put("sign", ChannelCrypto.sign(content(params), key));
        try {
            HttpRequest httpRequest = HttpRequest.newBuilder(URI.create(gateway(cfg)))
                    .timeout(Duration.ofSeconds(10))
                    .header("Content-Type", "application/x-www-form-urlencoded;charset=utf-8")
                    .POST(HttpRequest.BodyPublishers.ofString(form(params), StandardCharsets.UTF_8))
                    .build();
            HttpResponse<String> response =
                    http.send(httpRequest, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            JsonNode node = mapper.readTree(response.body()).path("alipay_trade_close_response");
            if ("10000".equals(node.path("code").asText())) {
                return true;
            }
            return "ACQ.TRADE_NOT_EXIST".equals(node.path("sub_code").asText());
        } catch (Exception e) {
            throw new IllegalStateException("调用支付宝关单失败：" + e.getMessage(), e);
        }
    }

    @Override
    public RefundResult refund(RefundRequest request) {
        PaymentChannelConfigService.ChannelConfig cfg = require();
        Map<String, String> params = common(cfg, "alipay.trade.refund");
        Map<String, Object> biz = new LinkedHashMap<>();
        biz.put("out_trade_no", request.outTradeNo());
        biz.put("refund_amount", yuan(request.amountCent()));
        biz.put("out_request_no", request.outRefundNo());
        if (request.reason() != null && !request.reason().isBlank()) {
            biz.put("refund_reason", truncate(request.reason(), 120));
        }
        params.put("biz_content", write(biz));
        PrivateKey key = ChannelCrypto.readPrivateKey(cfg.privateKeyPath());
        params.put("sign", ChannelCrypto.sign(content(params), key));
        try {
            HttpRequest httpRequest = HttpRequest.newBuilder(URI.create(gateway(cfg)))
                    .timeout(Duration.ofSeconds(10))
                    .header("Content-Type", "application/x-www-form-urlencoded;charset=utf-8")
                    .POST(HttpRequest.BodyPublishers.ofString(form(params), StandardCharsets.UTF_8))
                    .build();
            HttpResponse<String> response =
                    http.send(httpRequest, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            JsonNode node = mapper.readTree(response.body()).path("alipay_trade_refund_response");
            if (!"10000".equals(node.path("code").asText())) {
                return new RefundResult(false, null, node.path("sub_msg").asText("退款失败"));
            }
            return new RefundResult(
                    true, node.path("trade_no").asText(null), node.path("msg").asText("OK"));
        } catch (Exception e) {
            throw new IllegalStateException("调用支付宝退款失败：" + e.getMessage(), e);
        }
    }

    @Override
    public RefundQueryResult queryRefund(RefundQueryRequest request) {
        PaymentChannelConfigService.ChannelConfig cfg = require();
        Map<String, String> params = common(cfg, "alipay.trade.fastpay.refund.query");
        Map<String, Object> biz = new LinkedHashMap<>();
        biz.put("out_trade_no", request.outTradeNo());
        biz.put("out_request_no", request.outRefundNo());
        params.put("biz_content", write(biz));
        PrivateKey key = ChannelCrypto.readPrivateKey(cfg.privateKeyPath());
        params.put("sign", ChannelCrypto.sign(content(params), key));
        try {
            HttpRequest httpRequest = HttpRequest.newBuilder(URI.create(gateway(cfg)))
                    .timeout(Duration.ofSeconds(10))
                    .header("Content-Type", "application/x-www-form-urlencoded;charset=utf-8")
                    .POST(HttpRequest.BodyPublishers.ofString(form(params), StandardCharsets.UTF_8))
                    .build();
            HttpResponse<String> response =
                    http.send(httpRequest, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            JsonNode node = mapper.readTree(response.body()).path("alipay_trade_fastpay_refund_query_response");
            if (!"10000".equals(node.path("code").asText())) {
                return new RefundQueryResult(
                        "UNKNOWN", null, node.path("sub_msg").asText("退款查询失败"));
            }
            String status = node.path("refund_status").asText("UNKNOWN");
            if ("REFUND_SUCCESS".equals(status)) {
                return new RefundQueryResult("SUCCESS", null, status);
            }
            if ("REFUND_PROCESSING".equals(status)) {
                return new RefundQueryResult("PENDING", null, status);
            }
            if ("REFUND_FAIL".equals(status) || "REFUND_CLOSED".equals(status)) {
                return new RefundQueryResult("FAILED", null, "支付宝退款状态：" + status);
            }
            return new RefundQueryResult("UNKNOWN", null, "支付宝退款状态：" + status);
        } catch (Exception ex) {
            log.warn("查询支付宝退款 {} 失败：{}", request.outRefundNo(), ex.getMessage());
            return new RefundQueryResult("UNKNOWN", null, ex.getMessage());
        }
    }

    @Override
    public NotifyResult verifyNotify(Map<String, String> headers, String body) {
        Optional<PaymentChannelConfigService.ChannelConfig> found = config();
        if (found.isEmpty()) {
            return new NotifyResult(false, false, null, null, 0L, "支付宝通道未启用");
        }
        PaymentChannelConfigService.ChannelConfig cfg = found.get();
        try {
            Map<String, String> params = parseForm(body);
            String sign = params.remove("sign");
            params.remove("sign_type");
            PublicKey publicKey = ChannelCrypto.readPublicKey(cfg.platformCertPath());
            if (!ChannelCrypto.verify(content(params), sign, publicKey)) {
                return new NotifyResult(false, false, null, null, 0L, "支付宝回调验签失败");
            }
            String status = params.getOrDefault("trade_status", "");
            boolean paid = "TRADE_SUCCESS".equals(status) || "TRADE_FINISHED".equals(status);
            return new NotifyResult(
                    true,
                    paid,
                    params.get("out_trade_no"),
                    params.get("trade_no"),
                    cents(params.getOrDefault("total_amount", "0")),
                    status);
        } catch (Exception e) {
            log.warn("支付宝回调解析失败：{}", e.getMessage());
            return new NotifyResult(false, false, null, null, 0L, "支付宝回调解析失败");
        }
    }

    private Map<String, String> common(PaymentChannelConfigService.ChannelConfig cfg, String method) {
        Map<String, String> params = new TreeMap<>();
        params.put("app_id", cfg.appId());
        params.put("method", method);
        params.put("format", "JSON");
        params.put("charset", "utf-8");
        params.put("sign_type", "RSA2");
        params.put("timestamp", TS.format(LocalDateTime.now()));
        params.put("version", "1.0");
        return params;
    }

    /** 待签名串：参数名升序，剔除 sign/sign_type，空值不参与。 */
    static String content(Map<String, String> params) {
        return params.entrySet().stream()
                .filter(e -> e.getValue() != null && !e.getValue().isEmpty())
                .filter(e -> !"sign".equals(e.getKey()) && !"sign_type".equals(e.getKey()))
                .sorted(Map.Entry.comparingByKey())
                .map(e -> e.getKey() + "=" + e.getValue())
                .collect(Collectors.joining("&"));
    }

    private Map<String, String> parseForm(String body) {
        Map<String, String> params = new LinkedHashMap<>();
        if (body == null || body.isBlank()) {
            return params;
        }
        for (String pair : body.split("&")) {
            int idx = pair.indexOf('=');
            if (idx <= 0) {
                continue;
            }
            String key = URLDecoder.decode(pair.substring(0, idx), StandardCharsets.UTF_8);
            String value = URLDecoder.decode(pair.substring(idx + 1), StandardCharsets.UTF_8);
            params.put(key, value);
        }
        return params;
    }

    private Optional<PaymentChannelConfigService.ChannelConfig> config() {
        try {
            return configs.resolve(CHANNEL, null);
        } catch (RuntimeException e) {
            log.warn("读取支付宝通道配置失败：{}", e.getMessage());
            return Optional.empty();
        }
    }

    private PaymentChannelConfigService.ChannelConfig require() {
        return config().orElseThrow(() -> new IllegalStateException("支付宝通道未配置或未启用"));
    }

    private static String gateway(PaymentChannelConfigService.ChannelConfig cfg) {
        if (cfg.gatewayUrl() != null && !cfg.gatewayUrl().isBlank()) {
            return cfg.gatewayUrl().trim();
        }
        return "PROD".equals(cfg.env()) ? DEFAULT_PROD : DEFAULT_SANDBOX;
    }

    private String write(Object value) {
        try {
            return mapper.writeValueAsString(value);
        } catch (Exception e) {
            throw new IllegalStateException("支付宝请求体序列化失败", e);
        }
    }

    private static String form(Map<String, String> params) {
        return params.entrySet().stream()
                .map(e -> encode(e.getKey()) + "=" + encode(e.getValue()))
                .collect(Collectors.joining("&"));
    }

    private static String encode(String value) {
        return URLEncoder.encode(value == null ? "" : value, StandardCharsets.UTF_8);
    }

    private static String yuan(long cents) {
        return BigDecimal.valueOf(cents, 2).toPlainString();
    }

    private static long cents(String yuan) {
        if (yuan == null || yuan.isBlank()) {
            return 0L;
        }
        return new BigDecimal(yuan).movePointRight(2).longValue();
    }

    private static String truncate(String value, int max) {
        if (value == null) {
            return "";
        }
        return value.length() <= max ? value : value.substring(0, max);
    }
}
