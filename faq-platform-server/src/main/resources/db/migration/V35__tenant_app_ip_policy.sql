-- 接入应用 IP 白名单：模式挂 tenant_app，规则按应用维护
ALTER TABLE tenant_app
    ADD COLUMN ip_policy_mode VARCHAR(16) NOT NULL DEFAULT 'OFF'
        COMMENT 'IP 策略：OFF/OBSERVE/ENFORCE' AFTER expires_at;

CREATE TABLE tenant_app_ip_rule (
    id          BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    tenant_id   BIGINT UNSIGNED NOT NULL COMMENT '所属租户，用于隔离查询',
    app_id      VARCHAR(64)     NOT NULL COMMENT '接入应用标识',
    cidr        VARCHAR(64)     NOT NULL COMMENT '规范化后的 IPv4/IPv6 CIDR',
    remark      VARCHAR(255)    NULL COMMENT '用途备注',
    enabled     TINYINT(1)      NOT NULL DEFAULT 1,
    expires_at  DATETIME(3)     NULL COMMENT '为空表示长期有效',
    created_by  BIGINT UNSIGNED NULL COMMENT '创建人 user_account.id',
    created_at  DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at  DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3)
                ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_app_cidr (app_id, cidr),
    KEY idx_tenant_app (tenant_id, app_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT ='接入应用 IP 白名单';
