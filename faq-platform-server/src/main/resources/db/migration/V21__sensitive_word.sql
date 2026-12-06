-- ============================================================
-- V21：敏感词库
--
-- 三层结构：平台默认模板 ∪ 租户自定义词 − 租户白名单（action=ALLOW）。
-- 平台模板词用 tenant_id = 0 存放，便于与租户词共用一张表与同一套索引；
-- 模板升级只需替换模板行，租户侧无需复制，查询时并集即可自动生效。
--
-- 合规：模板以版本化数据包交付（data/sensitive/template-v{n}.csv），
-- 仓库与文档只保留类别与条数，不列具体词条。
-- ============================================================

CREATE TABLE sensitive_word (
    id          BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    tenant_id   BIGINT UNSIGNED NOT NULL DEFAULT 0 COMMENT '0 = 平台默认模板词',
    template_id BIGINT UNSIGNED NULL COMMENT '模板来源，租户词为空',
    word        VARCHAR(64)     NOT NULL,
    word_hash   CHAR(64)        NOT NULL COMMENT 'SHA-256(归一化词)，去重用',
    category    VARCHAR(16)     NOT NULL COMMENT 'ILLEGAL/POLITICAL/PORN/VIOLENCE/ABUSE/INSULT/AD/PRIVACY',
    action      VARCHAR(8)      NOT NULL DEFAULT 'BLOCK' COMMENT 'BLOCK/MASK/WARN/ALLOW',
    source      VARCHAR(16)     NOT NULL DEFAULT 'MANUAL' COMMENT 'SYSTEM/IMPORT/MANUAL',
    enabled     TINYINT(1)      NOT NULL DEFAULT 1,
    created_at  DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at  DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    created_by  BIGINT UNSIGNED NULL,
    updated_by  BIGINT UNSIGNED NULL,
    deleted     TINYINT(1)      NOT NULL DEFAULT 0,
    PRIMARY KEY (id),
    UNIQUE KEY uk_word_tenant (tenant_id, word_hash),
    KEY idx_word_tenant_cat (tenant_id, category, enabled)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT ='敏感词（平台模板 + 租户词）';

CREATE TABLE sensitive_word_template (
    id         BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    code       VARCHAR(32)     NOT NULL COMMENT '模板编码，如 default',
    name       VARCHAR(64)     NOT NULL,
    version    VARCHAR(16)     NOT NULL,
    word_count INT             NOT NULL DEFAULT 0,
    status     VARCHAR(16)     NOT NULL DEFAULT 'ACTIVE' COMMENT 'ACTIVE/ARCHIVED',
    created_at DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    deleted    TINYINT(1)      NOT NULL DEFAULT 0,
    PRIMARY KEY (id),
    UNIQUE KEY uk_template_code_version (code, version)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT ='敏感词模板版本';

CREATE TABLE sensitive_word_import (
    id            BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    tenant_id     BIGINT UNSIGNED NOT NULL,
    filename      VARCHAR(255)    NULL,
    total         INT             NOT NULL DEFAULT 0 COMMENT '解析出的行数',
    imported      INT             NOT NULL DEFAULT 0,
    skipped       INT             NOT NULL DEFAULT 0 COMMENT '重复/非法行',
    error_preview VARCHAR(1000)   NULL,
    operator      VARCHAR(64)     NULL,
    created_at    DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    KEY idx_word_import_tenant (tenant_id, created_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT ='敏感词导入记录';
