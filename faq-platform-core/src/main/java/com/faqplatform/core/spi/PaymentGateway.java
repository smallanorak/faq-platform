package com.faqplatform.core.spi;

import java.util.Map;

/**
 * 支付通道抽象：在线（微信/支付宝）、沙箱（Mock）与人工（MANUAL）共用一套下单/查单/回调语义。
 *
 * <p>实现方只负责与渠道交互与验签；订单状态、入账与幂等由计费模块统一处理，
 * 保证「在线回调」与「线下核销」走同一个入账函数。</p>
 */
public interface PaymentGateway {

    /** 通道标识，与 {@code payment_order.channel} 一致：MANUAL/WECHAT/ALIPAY/MOCK。 */
    String channel();

    /**
     * 是否已配置可用。默认 true；微信/支付宝要求商户配置启用且密钥齐全，
     * 未配置时不出现在门户可选通道里，下单直接报「通道未接入」。
     */
    default boolean available() {
        return true;
    }

    /** 下单；返回可展示给用户的支付地址，人工/对公转账可为 null。 */
    CreateResult create(CreateRequest request);

    /** 主动查单，用于「我已完成支付」与定时补偿。 */
    QueryResult query(String outTradeNo);

    /**
     * 关闭未支付订单。返回 true 表示渠道已关闭或订单在渠道侧不存在；false 表示暂时无法关闭。
     * 默认实现兼容人工/沙箱通道，真实通道必须调用渠道关单接口。
     */
    default boolean close(String outTradeNo) {
        return true;
    }

    /**
     * 原路退款。默认不支持；真实通道必须实现，人工/沙箱通道按各自语义覆盖。
     *
     * <p>实现方只负责调用渠道并返回结果，退款单状态、账单回退与余额扣减由计费模块统一处理。</p>
     */
    default RefundResult refund(RefundRequest request) {
        return new RefundResult(false, null, "该支付通道不支持自动退款");
    }

    /**
     * 查询退款结果，用于渠道调用超时或本地状态未知时的补偿。
     *
     * <p>默认返回 UNKNOWN，人工与沙箱通道不需要实现；真实通道必须按退款单号查询。</p>
     */
    default RefundQueryResult queryRefund(RefundQueryRequest request) {
        return new RefundQueryResult("UNKNOWN", null, "该支付通道不支持退款查询");
    }

    /**
     * 回调验签与解析。
     *
     * @return 验签失败返回 {@code verified=false}；成功时给出订单号、渠道单号与实付金额
     */
    NotifyResult verifyNotify(Map<String, String> headers, String body);

    /**
     * @param outTradeNo 平台订单号
     * @param amountCent 应付金额（分）
     * @param subject    订单标题
     * @param notifyUrl  回调地址，人工通道忽略
     */
    record CreateRequest(String outTradeNo, long amountCent, String subject, String notifyUrl) {}

    /** @param payUrl 收银台/二维码/跳转地址；人工通道返回 null，由前端展示对公信息 */
    record CreateResult(String payUrl, String channelTradeNo) {}

    /** @param state PAID/PENDING/CLOSED/UNKNOWN */
    record QueryResult(String state, String channelTradeNo, long amountCent, String message) {

        public boolean paid() {
            return "PAID".equals(state);
        }
    }

    /**
     * @param outTradeNo   平台订单号
     * @param outRefundNo  平台退款单号，渠道幂等键
     * @param amountCent   本次退款金额（分）
     * @param totalCent    订单原金额（分）
     * @param reason       退款原因
     */
    record RefundRequest(String outTradeNo, String outRefundNo, long amountCent, long totalCent, String reason) {}

    /**
     * @param success          渠道是否已受理退款
     * @param channelRefundNo  渠道退款单号
     * @param message          渠道返回说明，失败时写错误原因
     */
    record RefundResult(boolean success, String channelRefundNo, String message) {}

    /** @param outTradeNo 平台订单号；@param outRefundNo 平台退款单号 */
    record RefundQueryRequest(String outTradeNo, String outRefundNo) {}

    /**
     * @param state SUCCESS/PENDING/FAILED/UNKNOWN；SUCCESS 表示渠道已退款成功，
     *              FAILED 表示渠道明确拒绝或关闭，UNKNOWN 表示暂不可判定
     */
    record RefundQueryResult(String state, String channelRefundNo, String message) {

        public boolean success() {
            return "SUCCESS".equals(state);
        }

        public boolean failed() {
            return "FAILED".equals(state);
        }
    }

    /**
     * @param verified 验签是否通过
     * @param paid     是否支付成功（验签通过但渠道报失败时为 false）
     */
    record NotifyResult(
            boolean verified,
            boolean paid,
            String outTradeNo,
            String channelTradeNo,
            long amountCent,
            String message) {}
}
