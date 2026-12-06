-- ============================================================
-- V32：渠道对账差异
--
-- 只记录差异，不自动补账。渠道查单与本地订单状态/金额不一致时写一行，
-- 同一订单同一差异类型按 biz_date 去重，避免每日任务重复刷屏。
-- ============================================================

CREATE TABLE payment_reconcile_diff (
    id              BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    biz_date        DATE            NOT NULL COMMENT '对账业务日',
    channel         VARCHAR(16)     NOT NULL,
    out_trade_no    VARCHAR(64)     NOT NULL,
    diff_type       VARCHAR(32)     NOT NULL COMMENT 'LOCAL_PAID_CHANNEL_UNPAID/LOCAL_UNPAID_CHANNEL_PAID/AMOUNT_MISMATCH/LOCAL_PENDING_CHANNEL_CLOSED/QUERY_FAILED',
    local_status    VARCHAR(16)     NULL,
    channel_status  VARCHAR(16)     NULL,
    expected_cent   BIGINT          NOT NULL DEFAULT 0,
    actual_cent     BIGINT          NOT NULL DEFAULT 0,
    detail          VARCHAR(500)    NULL,
    status          VARCHAR(16)     NOT NULL DEFAULT 'OPEN' COMMENT 'OPEN/RESOLVED/IGNORED',
    resolved_by     VARCHAR(64)     NULL,
    resolved_note   VARCHAR(255)    NULL,
    resolved_at     DATETIME(3)     NULL,
    created_at      DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at      DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_reconcile_diff (biz_date, out_trade_no, diff_type),
    KEY idx_reconcile_status (status, biz_date)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT ='渠道对账差异';
