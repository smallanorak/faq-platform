-- ============================================================
-- V28：计费账户、同步计量与订阅单活跃
--
-- 目标：
--   1. 计费不再依赖 qa_stat_daily（异步队列可能丢事件），改为问答返回前同步写 meter；
--   2. 额度判断从“次数”升级为“余额 + 授信 + 实时未出账 + 预留 + 消费上限”；
--   3. subscription 增加唯一 ACTIVE 约束，避免并发回调产生两条生效订阅。
--
-- 金额单位一律为分；所有业务表带 tenant_id，唯一键包含 tenant_id，不建外键。
-- ============================================================

CREATE TABLE billing_account (
    id                BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    tenant_id         BIGINT UNSIGNED NOT NULL,
    credit_limit_cent BIGINT          NOT NULL DEFAULT 0 COMMENT '授信额度，0 表示纯预存',
    spend_cap_cent    BIGINT          NOT NULL DEFAULT 0 COMMENT '单周期消费上限，0 表示不额外限制',
    reserved_cent     BIGINT          NOT NULL DEFAULT 0 COMMENT '当前预留金额，预授权释放时回退',
    status            VARCHAR(16)     NOT NULL DEFAULT 'ENABLED' COMMENT 'ENABLED/SUSPENDED',
    created_at        DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at        DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_billing_account_tenant (tenant_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT ='租户计费账户';

CREATE TABLE billing_meter_event (
    id                BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    tenant_id         BIGINT UNSIGNED NOT NULL,
    trace_id          VARCHAR(64)     NOT NULL,
    calls             BIGINT          NOT NULL DEFAULT 0,
    prompt_tokens     BIGINT          NOT NULL DEFAULT 0,
    completion_tokens BIGINT          NOT NULL DEFAULT 0,
    source            VARCHAR(16)     NOT NULL,
    stat_date         DATE            NOT NULL,
    created_at        DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_meter_event_trace (tenant_id, trace_id),
    KEY idx_meter_event_tenant_date (tenant_id, stat_date)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT ='计费计量事件（幂等源）';

CREATE TABLE billing_meter_daily (
    id                BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    tenant_id         BIGINT UNSIGNED NOT NULL,
    stat_date         DATE            NOT NULL,
    calls             BIGINT          NOT NULL DEFAULT 0,
    prompt_tokens     BIGINT          NOT NULL DEFAULT 0,
    completion_tokens BIGINT          NOT NULL DEFAULT 0,
    amount_cent       BIGINT          NOT NULL DEFAULT 0 COMMENT '按套餐单价估算的未出账金额',
    created_at        DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at        DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_meter_daily_tenant_date (tenant_id, stat_date),
    KEY idx_meter_daily_date (stat_date, tenant_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT ='计费日汇总（同步写入）';

CREATE TABLE billing_reservation (
    id            BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    tenant_id     BIGINT UNSIGNED NOT NULL,
    trace_id      VARCHAR(64)     NOT NULL,
    reserved_cent BIGINT          NOT NULL DEFAULT 0,
    status        VARCHAR(16)     NOT NULL DEFAULT 'RESERVED' COMMENT 'RESERVED/SETTLED/RELEASED',
    expires_at    DATETIME(3)     NOT NULL,
    created_at    DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at    DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_reservation_trace (tenant_id, trace_id),
    KEY idx_reservation_expire (status, expires_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT ='计费预授权';

-- 订阅唯一 ACTIVE：active_flag=1 表示占用活跃位，其余为 NULL；MySQL 唯一键允许多个 NULL。
-- 迁移前先清理历史重复：每个租户保留 end_at 最大的一条，其余置 EXPIRED。
UPDATE subscription s
    JOIN (
        SELECT id
        FROM (
                 SELECT id,
                        ROW_NUMBER() OVER (PARTITION BY tenant_id ORDER BY end_at DESC, id DESC) AS rn
                 FROM subscription
                 WHERE status IN ('TRIAL', 'ACTIVE', 'PAST_DUE')
             ) ranked
        WHERE ranked.rn > 1
    ) dup ON s.id = dup.id
SET s.status = 'EXPIRED';

ALTER TABLE subscription
    ADD COLUMN active_flag TINYINT NULL COMMENT '活跃位：TRIAL/ACTIVE/PAST_DUE 为 1，其余 NULL',
    ADD COLUMN cancel_at_period_end TINYINT(1) NOT NULL DEFAULT 0 COMMENT '到期不续订',
    ADD COLUMN canceled_at DATETIME(3) NULL COMMENT '用户取消时间';

UPDATE subscription
SET active_flag = CASE WHEN status IN ('TRIAL', 'ACTIVE', 'PAST_DUE') THEN 1 ELSE NULL END;

ALTER TABLE subscription
    ADD UNIQUE KEY uk_sub_active (tenant_id, active_flag);

ALTER TABLE tenant
    ADD COLUMN timezone VARCHAR(64) NOT NULL DEFAULT 'Asia/Shanghai' COMMENT '计费/统计日界时区',
    ADD COLUMN data_retention_days INT NOT NULL DEFAULT 180 COMMENT '业务数据保留天数，0 表示不自动清理';

ALTER TABLE qa_call_log
    ADD KEY idx_call_log_created_tenant (created_at, tenant_id);
