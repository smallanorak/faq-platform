package com.faqplatform.billing.payment;

import com.faqplatform.core.spi.PaymentGateway;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 沙箱通道：用于没有真实商户号时跑通「下单 → 支付 → 回调 → 入账 → 账单」全链路。
 *
 * <p>回调体是 JSON：{@code {"outTradeNo":"P...","amountCent":100,"paid":true}}，不做签名，
 * 因此只在 {@code faq.billing.mock-enabled=true} 时装配，生产必须关闭。</p>
 */
public class MockPaymentGateway implements PaymentGateway {

    private static final Logger log = LoggerFactory.getLogger(MockPaymentGateway.class);

    private final String payBaseUrl;

    public MockPaymentGateway(String payBaseUrl) {
        this.payBaseUrl = payBaseUrl == null ? "" : payBaseUrl.replaceAll("/+$", "");
    }

    @Override
    public String channel() {
        return "MOCK";
    }

    @Override
    public CreateResult create(CreateRequest request) {
        return new CreateResult(payBaseUrl + "/pay/mock/" + request.outTradeNo(), "MOCK-" + request.outTradeNo());
    }

    @Override
    public QueryResult query(String outTradeNo) {
        return new QueryResult("UNKNOWN", null, 0L, "沙箱订单以支付页回调为准");
    }

    @Override
    public RefundResult refund(RefundRequest request) {
        return new RefundResult(true, "MOCK-REFUND-" + request.outRefundNo(), "sandbox");
    }

    @Override
    public NotifyResult verifyNotify(Map<String, String> headers, String body) {
        try {
            com.fasterxml.jackson.databind.JsonNode node =
                    new com.fasterxml.jackson.databind.ObjectMapper().readTree(body == null ? "" : body);
            String outTradeNo = node.path("outTradeNo").asText(null);
            long amountCent = node.path("amountCent").asLong(0L);
            boolean paid = node.path("paid").asBoolean(true);
            if (outTradeNo == null || outTradeNo.isBlank()) {
                return new NotifyResult(false, false, null, null, 0L, "缺少 outTradeNo");
            }
            return new NotifyResult(true, paid, outTradeNo, "MOCK-" + outTradeNo, amountCent, "sandbox");
        } catch (Exception e) {
            log.warn("沙箱回调解析失败: {}", e.getMessage());
            return new NotifyResult(false, false, null, null, 0L, "回调体不是合法 JSON");
        }
    }
}
