-- ============================================================
-- V34：退款资金预留、状态机与补偿字段
--
-- 目标：
--   1. 订单/账单退款先预留资金，再调渠道，避免并发退款把同一笔钱退两次；
--   2. 退款单引入状态机与重试字段，渠道成功但本地失败时可自动补偿；
--   3. 账单退款单独落 bill_refund，确保账单回退只执行一次；
--   4. 历史退款单按旧状态回填到新状态机。
--
-- 兼容性：
--   payment_refund.idempotency_key 先保持可空，兼容滚动发布期间旧实例的 INSERT；
--   旧实例完全下线后再由后续迁移收紧为 NOT NULL。
-- ============================================================

ALTER TABLE payment_order
    ADD COLUMN refunding_cent BIGINT NOT NULL DEFAULT 0 COMMENT '在途退款预留金额（分）' AFTER refund_cent;

ALTER TABLE bill
    ADD COLUMN refunding_cent BIGINT NOT NULL DEFAULT 0 COMMENT '在途退款预留金额（分）' AFTER paid_cent;

ALTER TABLE billing_reservation
    ADD COLUMN kind VARCHAR(16) NOT NULL DEFAULT 'QUOTA' COMMENT '预留类型：QUOTA/REFUND' AFTER trace_id;

ALTER TABLE payment_refund
    MODIFY COLUMN status VARCHAR(24) NOT NULL DEFAULT 'PENDING' COMMENT 'PENDING/CHANNEL_PROCESSING/CHANNEL_SUCCESS/SUCCESS/FAILED/UNKNOWN/MANUAL_REVIEW',
    ADD COLUMN idempotency_key VARCHAR(128) NULL COMMENT '平台幂等键；V34 暂可空，兼容旧实例' AFTER out_refund_no,
    ADD COLUMN attempts INT NOT NULL DEFAULT 0 COMMENT '补偿尝试次数' AFTER status,
    ADD COLUMN next_retry_at DATETIME(3) NULL COMMENT '下次补偿时间' AFTER attempts,
    ADD COLUMN last_attempt_at DATETIME(3) NULL COMMENT '最后一次补偿时间' AFTER next_retry_at,
    ADD COLUMN local_done TINYINT(1) NOT NULL DEFAULT 0 COMMENT '本地回退是否已完成' AFTER last_attempt_at,
    ADD UNIQUE KEY uk_refund_idempotency (tenant_id, idempotency_key);

CREATE TABLE bill_refund (
    id            BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    tenant_id     BIGINT UNSIGNED NOT NULL,
    bill_id       BIGINT UNSIGNED NOT NULL,
    out_refund_no VARCHAR(64)     NOT NULL COMMENT '平台退款单号',
    amount_cent   BIGINT          NOT NULL COMMENT '本次账单退款金额（分）',
    status        VARCHAR(16)     NOT NULL DEFAULT 'PENDING' COMMENT 'PENDING/APPLIED/FAILED',
    applied_at    DATETIME(3)     NULL COMMENT '账单回退完成时间',
    created_at    DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at    DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_bill_refund_no (out_refund_no),
    KEY idx_bill_refund_bill (bill_id, status)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT ='账单退款回退记录';

-- 历史退款单：幂等键回填为退款单号，本地已完成与渠道已成功的状态分开。
UPDATE payment_refund
SET idempotency_key = out_refund_no
WHERE idempotency_key IS NULL;

UPDATE payment_refund
SET local_done = 1
WHERE status = 'SUCCESS';

-- 旧逻辑在渠道已退款、本地失败时写 FAILED + 固定前缀；这些单子不能再次调渠道。
UPDATE payment_refund
SET status = 'CHANNEL_SUCCESS',
    local_done = 0
WHERE status = 'FAILED'
  AND error_msg LIKE '渠道已退款%';

-- 旧 PENDING 无法判断渠道是否已受理，交给补偿任务查询后再决定。
UPDATE payment_refund
SET status = 'UNKNOWN'
WHERE status = 'PENDING';

-- 订单在途退款预留：所有尚未完成本地回退的退款单。
UPDATE payment_order o
    JOIN (
        SELECT out_trade_no, SUM(amount_cent) AS amount_cent
        FROM payment_refund
        WHERE status IN ('PENDING', 'CHANNEL_PROCESSING', 'UNKNOWN', 'CHANNEL_SUCCESS')
        GROUP BY out_trade_no
    ) r ON r.out_trade_no = o.out_trade_no
SET o.refunding_cent = r.amount_cent;

-- 历史账单退款：已成功的直接记为 APPLIED；仍在途（含旧 PENDING 回填后的 UNKNOWN）记为 PENDING，
-- 保证补偿任务查到渠道成功时能找到对应的 bill_refund 记录。
INSERT INTO bill_refund (tenant_id, bill_id, out_refund_no, amount_cent, status, applied_at)
SELECT r.tenant_id,
       o.bill_id,
       r.out_refund_no,
       r.amount_cent,
       CASE WHEN r.status = 'SUCCESS' THEN 'APPLIED' ELSE 'PENDING' END,
       CASE WHEN r.status = 'SUCCESS' THEN CURRENT_TIMESTAMP(3) ELSE NULL END
FROM payment_refund r
         JOIN payment_order o
              ON o.out_trade_no = r.out_trade_no
                  AND o.tenant_id = r.tenant_id
WHERE o.scene = 'BILL'
  AND o.bill_id IS NOT NULL
  AND r.status IN ('SUCCESS', 'CHANNEL_SUCCESS', 'CHANNEL_PROCESSING', 'UNKNOWN')
  AND NOT EXISTS (SELECT 1 FROM bill_refund br WHERE br.out_refund_no = r.out_refund_no);

UPDATE bill b
    JOIN (
        SELECT bill_id, SUM(amount_cent) AS amount_cent
        FROM bill_refund
        WHERE status = 'PENDING'
        GROUP BY bill_id
    ) r ON r.bill_id = b.id
SET b.refunding_cent = r.amount_cent;
