-- V9: 租户 WebHook 订阅与投递记录
--
-- 订阅表存回调地址与 HMAC 密钥；投递表按事件一行，先落库再由调度任务投递，
-- 这样事务提交后不会因为 HTTP 抖动丢失事件，失败也能退避重试。

CREATE TABLE IF NOT EXISTS tenant_webhook (
    id         BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
    tenant_id  BIGINT       NOT NULL COMMENT '租户',
    url        VARCHAR(500) NOT NULL COMMENT '回调地址，仅 http/https',
    secret     VARCHAR(128) NOT NULL COMMENT 'HMAC-SHA256 签名密钥',
    events     VARCHAR(255) NOT NULL DEFAULT '*' COMMENT '订阅事件，逗号分隔；* 全部，faq.* 前缀匹配',
    enabled    TINYINT      NOT NULL DEFAULT 1 COMMENT '是否启用',
    remark     VARCHAR(200)          DEFAULT NULL COMMENT '备注',
    created_at TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    updated_at TIMESTAMP             DEFAULT NULL COMMENT '最后修改时间',
    deleted    TINYINT      NOT NULL DEFAULT 0 COMMENT '软删标记',
    PRIMARY KEY (id),
    KEY idx_webhook_tenant (tenant_id, deleted)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4 COMMENT ='租户 WebHook 订阅';

CREATE TABLE IF NOT EXISTS webhook_delivery (
    id            BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
    tenant_id     BIGINT       NOT NULL COMMENT '租户',
    webhook_id    BIGINT       NOT NULL COMMENT '订阅 ID',
    event_type    VARCHAR(64)  NOT NULL COMMENT '事件类型，如 faq.published',
    payload       TEXT         NOT NULL COMMENT '投递报文（JSON）',
    status        VARCHAR(16)  NOT NULL DEFAULT 'PENDING' COMMENT 'PENDING/SUCCESS/FAILED',
    attempts      INT          NOT NULL DEFAULT 0 COMMENT '已尝试次数',
    next_retry_at TIMESTAMP    NOT NULL COMMENT '下次尝试时间',
    response_code INT                   DEFAULT NULL COMMENT '最近一次响应码',
    last_error    VARCHAR(500)          DEFAULT NULL COMMENT '最近一次失败原因',
    created_at    TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '入队时间',
    delivered_at  TIMESTAMP             DEFAULT NULL COMMENT '投递成功时间',
    PRIMARY KEY (id),
    KEY idx_delivery_due (status, next_retry_at),
    KEY idx_delivery_webhook (webhook_id, id)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4 COMMENT ='WebHook 投递记录';
