-- ============================================================
-- V27：账单已付金额
--
-- 余额支付支持部分扣款：余额不够时先扣现有余额，账单状态置 PARTIAL，
-- 后续充值后可继续支付。只靠 status 无法知道还差多少，因此单独记 paid_cent。
-- ============================================================

ALTER TABLE bill
    ADD COLUMN paid_cent BIGINT NOT NULL DEFAULT 0 COMMENT '已付金额（分），支持部分支付' AFTER amount_cent;
