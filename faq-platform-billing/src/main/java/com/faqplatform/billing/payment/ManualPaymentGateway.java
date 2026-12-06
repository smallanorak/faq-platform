package com.faqplatform.billing.payment;

import com.faqplatform.core.spi.PaymentGateway;
import java.util.Map;

/**
 * 人工/对公转账通道：下单只生成订单，不产生支付链接；入账由平台运营在后台核销。
 *
 * <p>不实现回调验签，任何伪造的回调都视为验签失败。</p>
 */
public class ManualPaymentGateway implements PaymentGateway {

    @Override
    public String channel() {
        return "MANUAL";
    }

    @Override
    public CreateResult create(CreateRequest request) {
        return new CreateResult(null, null);
    }

    @Override
    public QueryResult query(String outTradeNo) {
        return new QueryResult("UNKNOWN", null, 0L, "人工通道需后台核销");
    }

    @Override
    public RefundResult refund(RefundRequest request) {
        return new RefundResult(true, "MANUAL-REFUND-" + request.outRefundNo(), "线下退款由运营确认");
    }

    @Override
    public NotifyResult verifyNotify(Map<String, String> headers, String body) {
        return new NotifyResult(false, false, null, null, 0L, "人工通道不支持回调");
    }
}
