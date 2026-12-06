-- 支付订单迟到支付标记：订单过期关单后，渠道仍可能完成扣款。
-- 允许 CLOSED -> PAID 入账，并留下 late_paid 供对账识别。
ALTER TABLE payment_order
    ADD COLUMN late_paid TINYINT(1) NOT NULL DEFAULT 0 AFTER paid_at;

CREATE INDEX idx_payment_order_status_expire ON payment_order (status, expire_at);
