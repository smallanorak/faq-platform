-- 租户场景话术：开场白、兜底、转人工提示、结束语。
-- 与 faq_item 的区别：话术不参与召回，只按场景整段取用；
-- 同一租户同一场景最多一条启用记录（由业务层校验，软删场景无法用唯一索引表达）。
CREATE TABLE tenant_phrase
(
    id         BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    tenant_id  BIGINT UNSIGNED NOT NULL,
    scene      VARCHAR(32)     NOT NULL COMMENT 'GREETING/FALLBACK/TRANSFER_HUMAN/CLOSING',
    title      VARCHAR(100)    NULL COMMENT '显示名，便于管理台识别',
    content    VARCHAR(2000)   NOT NULL COMMENT '话术正文',
    sort_no    INT             NOT NULL DEFAULT 0 COMMENT '同场景多条时的展示顺序',
    enabled    TINYINT(1)      NOT NULL DEFAULT 1 COMMENT '0 停用 / 1 启用',
    remark     VARCHAR(255)    NULL,
    created_at DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    deleted    TINYINT(1)      NOT NULL DEFAULT 0,
    PRIMARY KEY (id),
    KEY idx_tenant_scene (tenant_id, scene, enabled, deleted)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4 COMMENT ='租户场景话术';
