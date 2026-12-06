-- ============================================================
-- V23：支付订单补套餐信息
--
-- 订阅单必须记住买的是哪个套餐、买几个月，回调时才能激活正确的订阅；
-- 原来的 payment_order 只区分 RECHARGE/SUBSCRIBE，缺这两个字段无法幂等重放。
-- ============================================================

ALTER TABLE payment_order
    ADD COLUMN plan_code     VARCHAR(32) NULL COMMENT 'SUBSCRIBE 场景的套餐编码' AFTER scene,
    ADD COLUMN period_months INT         NOT NULL DEFAULT 1 COMMENT 'SUBSCRIBE 购买月数' AFTER plan_code;
