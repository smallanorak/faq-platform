-- ============================================================
-- V33：计费通知（催缴/到期/异常）
--
-- Dunning 不直接改余额或停服，只生成站内通知：
--   订阅即将到期、订阅已过宽限、账单逾期、支付失败。
-- dedup_key 保证同一对象同一天只生成一条，门户可标记已读。
-- ============================================================

CREATE TABLE billing_notice (
    id          BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    tenant_id   BIGINT UNSIGNED NOT NULL,
    notice_type VARCHAR(32)     NOT NULL COMMENT 'SUBSCRIPTION_EXPIRING/SUBSCRIPTION_PAST_DUE/BILL_OVERDUE/PAYMENT_FAILED',
    level       VARCHAR(8)      NOT NULL DEFAULT 'WARN' COMMENT 'INFO/WARN/URGENT',
    title       VARCHAR(128)    NOT NULL,
    content     VARCHAR(500)    NULL,
    ref_type    VARCHAR(32)     NULL,
    ref_id      VARCHAR(64)     NULL,
    dedup_key   VARCHAR(128)    NOT NULL,
    status      VARCHAR(16)     NOT NULL DEFAULT 'UNREAD' COMMENT 'UNREAD/READ',
    read_at     DATETIME(3)     NULL,
    created_at  DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_notice_dedup (dedup_key),
    KEY idx_notice_tenant (tenant_id, status, created_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT ='计费通知';
