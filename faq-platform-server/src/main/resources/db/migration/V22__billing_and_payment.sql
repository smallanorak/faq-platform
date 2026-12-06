-- ============================================================
-- V22：计费与支付
--
-- 计费两种模式并存：
--   TIME    周期订阅含额度，超量按单价从余额扣
--   TRAFFIC 预充值余额，按千次/千 token 单价扣
-- 金额一律 BIGINT 存"分"，避免浮点累计误差；余额只能通过 ledger_entry 变动。
--
-- 支付：微信/支付宝/沙箱/人工四条通道共用同一张订单表与同一个入账函数；
-- 商户号、密钥、证书全部在 payment_channel_config 里配置，切生产不改代码。
-- ============================================================

CREATE TABLE plan (
    id                    BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    code                  VARCHAR(32)     NOT NULL,
    name                  VARCHAR(64)     NOT NULL,
    billing_mode          VARCHAR(16)     NOT NULL COMMENT 'TIME/TRAFFIC',
    price_cent            BIGINT          NOT NULL DEFAULT 0 COMMENT 'TIME 套餐价；TRAFFIC 为 0',
    period                VARCHAR(8)      NULL COMMENT 'MONTH/YEAR；TRAFFIC 为空',
    included_calls        BIGINT          NOT NULL DEFAULT 0 COMMENT '周期内包含调用数，0 不限',
    included_tokens       BIGINT          NOT NULL DEFAULT 0,
    overage_calls_cent    BIGINT          NOT NULL DEFAULT 0 COMMENT '每 1000 次超额单价（分）',
    overage_tokens_cent   BIGINT          NOT NULL DEFAULT 0 COMMENT '每 1000 token 超额单价（分）',
    max_qps               INT             NOT NULL DEFAULT 20,
    max_faq               INT             NOT NULL DEFAULT 5000,
    allow_custom_model    TINYINT(1)      NOT NULL DEFAULT 0,
    trial_days            INT             NOT NULL DEFAULT 0,
    status                VARCHAR(16)     NOT NULL DEFAULT 'ENABLED',
    sort_no               INT             NOT NULL DEFAULT 0,
    created_at            DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at            DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    deleted               TINYINT(1)      NOT NULL DEFAULT 0,
    PRIMARY KEY (id),
    UNIQUE KEY uk_plan_code (code)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT ='套餐';

CREATE TABLE subscription (
    id         BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    tenant_id  BIGINT UNSIGNED NOT NULL,
    plan_code  VARCHAR(32)     NOT NULL,
    status     VARCHAR(16)     NOT NULL COMMENT 'TRIAL/ACTIVE/PAST_DUE/EXPIRED/CANCELED',
    start_at   DATETIME(3)     NOT NULL,
    end_at     DATETIME(3)     NULL COMMENT '空表示长期有效',
    auto_renew TINYINT(1)      NOT NULL DEFAULT 0,
    created_at DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    deleted    TINYINT(1)      NOT NULL DEFAULT 0,
    PRIMARY KEY (id),
    KEY idx_sub_tenant (tenant_id, status, end_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT ='订阅';

CREATE TABLE ledger_entry (
    id                BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    tenant_id         BIGINT UNSIGNED NOT NULL,
    type              VARCHAR(16)     NOT NULL COMMENT 'RECHARGE/CONSUME/REFUND/GRANT/ADJUST',
    amount_cent       BIGINT          NOT NULL COMMENT '正入账、负出账',
    balance_after_cent BIGINT         NOT NULL COMMENT '变动后余额，便于对账直接取末行',
    ref_type          VARCHAR(32)     NULL COMMENT 'BILL/ORDER/METER/MANUAL',
    ref_id            VARCHAR(64)     NULL,
    idempotency_key   VARCHAR(64)     NOT NULL COMMENT '重复计量/重复回调的唯一闸门',
    remark            VARCHAR(255)    NULL,
    created_at        DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_ledger_idem (idempotency_key),
    KEY idx_ledger_tenant (tenant_id, created_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT ='余额流水';

CREATE TABLE bill (
    id           BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    tenant_id    BIGINT UNSIGNED NOT NULL,
    period       CHAR(7)         NOT NULL COMMENT 'YYYY-MM',
    billing_mode VARCHAR(16)     NOT NULL,
    calls        BIGINT          NOT NULL DEFAULT 0,
    tokens       BIGINT          NOT NULL DEFAULT 0,
    amount_cent  BIGINT          NOT NULL DEFAULT 0,
    status       VARCHAR(16)     NOT NULL DEFAULT 'DRAFT' COMMENT 'DRAFT/ISSUED/PAID/VOID',
    issued_at    DATETIME(3)     NULL,
    paid_at      DATETIME(3)     NULL,
    created_at   DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at   DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_bill_tenant_period (tenant_id, period)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT ='账单';

CREATE TABLE bill_item (
    id              BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    bill_id         BIGINT UNSIGNED NOT NULL,
    item_type       VARCHAR(16)     NOT NULL COMMENT 'SUBSCRIPTION/CALLS/TOKENS/OVERAGE',
    quantity        BIGINT          NOT NULL,
    unit_price_cent BIGINT          NOT NULL,
    amount_cent     BIGINT          NOT NULL,
    created_at      DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    KEY idx_bill_item (bill_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT ='账单明细';

CREATE TABLE payment_order (
    id               BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    tenant_id        BIGINT UNSIGNED NOT NULL,
    bill_id          BIGINT UNSIGNED NULL,
    scene            VARCHAR(16)     NOT NULL DEFAULT 'RECHARGE' COMMENT 'RECHARGE/SUBSCRIBE',
    channel          VARCHAR(16)     NOT NULL COMMENT 'MANUAL/WECHAT/ALIPAY/MOCK',
    amount_cent      BIGINT          NOT NULL,
    status           VARCHAR(16)     NOT NULL DEFAULT 'PENDING' COMMENT 'PENDING/PAID/FAILED/CLOSED/REFUNDED',
    out_trade_no     VARCHAR(64)     NOT NULL COMMENT '平台商户订单号',
    channel_trade_no VARCHAR(64)     NULL,
    pay_url          VARCHAR(512)    NULL,
    expire_at        DATETIME(3)     NULL,
    paid_at          DATETIME(3)     NULL,
    created_at       DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at       DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_out_trade_no (out_trade_no),
    KEY idx_order_tenant (tenant_id, status, created_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT ='支付订单';

CREATE TABLE payment_channel_config (
    id          BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    channel     VARCHAR(16)     NOT NULL COMMENT 'WECHAT/ALIPAY',
    env         VARCHAR(16)     NOT NULL DEFAULT 'SANDBOX' COMMENT 'SANDBOX/PROD',
    merchant_id VARCHAR(64)     NOT NULL COMMENT '商户号；虚拟号填沙箱商户号',
    app_id      VARCHAR(64)     NULL,
    notify_url  VARCHAR(255)    NULL,
    api_key_enc VARCHAR(512)    NULL COMMENT 'AES-GCM 密文',
    cert_path   VARCHAR(255)    NULL COMMENT '证书路径（挂载卷）',
    enabled     TINYINT(1)      NOT NULL DEFAULT 0,
    remark      VARCHAR(255)    NULL,
    created_at  DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at  DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    created_by  BIGINT UNSIGNED NULL,
    updated_by  BIGINT UNSIGNED NULL,
    deleted     TINYINT(1)      NOT NULL DEFAULT 0,
    PRIMARY KEY (id),
    UNIQUE KEY uk_channel_env (channel, env)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT ='支付通道配置';

CREATE TABLE payment_notify_log (
    id            BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    channel       VARCHAR(16)     NOT NULL,
    out_trade_no  VARCHAR(64)     NOT NULL,
    body          TEXT            NULL COMMENT '回调原文，排障用，保留 90 天',
    signature_ok  TINYINT(1)      NOT NULL DEFAULT 0,
    processed     TINYINT(1)      NOT NULL DEFAULT 0,
    error_msg     VARCHAR(255)    NULL,
    created_at    DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    KEY idx_notify_trade (out_trade_no, created_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT ='支付回调日志';

-- 计费口径：qa_stat_daily 原来只有请求维度，账单需要"计费调用"与 token 口径
ALTER TABLE qa_stat_daily
    ADD COLUMN billable_calls BIGINT NOT NULL DEFAULT 0 COMMENT '计费调用数，REJECTED 不计' AFTER rejected,
    ADD COLUMN prompt_tokens BIGINT NOT NULL DEFAULT 0 AFTER billable_calls,
    ADD COLUMN completion_tokens BIGINT NOT NULL DEFAULT 0 AFTER prompt_tokens;

-- 内置套餐：门户首屏与试用开通都依赖这四行
INSERT INTO plan (code, name, billing_mode, price_cent, period, included_calls, included_tokens,
                  overage_calls_cent, overage_tokens_cent, max_qps, max_faq, allow_custom_model,
                  trial_days, status, sort_no)
VALUES ('TRIAL', '试用版', 'TIME', 0, 'MONTH', 1000, 100000, 0, 0, 10, 500, 0, 14, 'ENABLED', 10),
       ('PAYG', '按量付费', 'TRAFFIC', 0, NULL, 0, 0, 150, 200, 20, 5000, 0, 0, 'ENABLED', 20),
       ('BASIC', '基础版', 'TIME', 9900, 'MONTH', 20000, 2000000, 150, 200, 30, 5000, 0, 0, 'ENABLED', 30),
       ('PRO', '专业版', 'TIME', 39900, 'MONTH', 100000, 10000000, 120, 150, 50, 20000, 1, 0, 'ENABLED', 40);
