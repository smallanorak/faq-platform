-- ============================================================
-- V31：退款
--
-- 退款按「一笔订单可多次部分退款」建模：
--   payment_refund 保存每次退款的渠道单号、金额与状态；
--   payment_order.refund_cent 汇总已退金额，refunded_at 记录最后一次退款时间。
-- 渠道退款成功后才写本地退款成功；渠道成功、本地失败时置 FAILED 并保留错误信息，由人工对账处理。
-- ============================================================

ALTER TABLE payment_order
    ADD COLUMN refund_cent BIGINT NOT NULL DEFAULT 0 COMMENT '累计已退金额（分）' AFTER paid_at,
    ADD COLUMN refunded_at DATETIME(3) NULL COMMENT '最后一次退款成功时间' AFTER refund_cent;

CREATE TABLE payment_refund (
    id                BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    tenant_id         BIGINT UNSIGNED NOT NULL,
    out_trade_no      VARCHAR(64)     NOT NULL,
    out_refund_no     VARCHAR(64)     NOT NULL COMMENT '平台退款单号，渠道幂等键',
    channel           VARCHAR(16)     NOT NULL,
    amount_cent       BIGINT          NOT NULL COMMENT '本次退款金额（分）',
    total_cent        BIGINT          NOT NULL COMMENT '订单原金额（分）',
    reason            VARCHAR(255)    NULL,
    status            VARCHAR(16)     NOT NULL DEFAULT 'PENDING' COMMENT 'PENDING/SUCCESS/FAILED',
    channel_refund_no VARCHAR(64)     NULL,
    operator          VARCHAR(64)     NULL,
    error_msg         VARCHAR(255)    NULL,
    created_at        DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at        DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_out_refund_no (out_refund_no),
    KEY idx_refund_order (out_trade_no, status),
    KEY idx_refund_tenant (tenant_id, created_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT ='支付退款单';
