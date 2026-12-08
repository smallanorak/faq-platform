-- 模型测试连接记录：平台默认与自有模型都落一条，门户展示最近结果用于定位网络、Key、模型名问题。
-- 只保留排障所需字段，不存 API Key 明文；message 截断到 500 字。
CREATE TABLE tenant_model_probe_log (
    id         BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    tenant_id  BIGINT UNSIGNED NOT NULL,
    source     VARCHAR(16)     NOT NULL COMMENT 'PLATFORM/CUSTOM',
    base_url   VARCHAR(255)    NULL,
    model      VARCHAR(64)     NULL,
    ok         TINYINT(1)      NOT NULL,
    status     VARCHAR(16)     NOT NULL COMMENT 'OK/FAILED/NOT_CONFIGURED',
    latency_ms BIGINT          NOT NULL DEFAULT 0,
    message    VARCHAR(500)    NULL,
    created_at DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    KEY idx_model_probe_tenant_time (tenant_id, created_at, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='模型测试连接记录';
