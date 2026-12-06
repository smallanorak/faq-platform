-- ============================================================
-- V20：租户自服务与模型配置
--
-- 1) tenant 增加接入模式（FAQ/BOT/BOTH）、套餐、归属账号、试用到期、引导完成标记。
--    存量租户统一迁到 BOTH：升级前它们的行为取决于是否装配了 LLM，迁移成 BOTH 才能保持
--    "原来能生成的继续生成"，避免 FAQ 默认值把线上生成悄悄关掉。
-- 2) tenant_app 增加备注、创建人与最近调用时间，供门户展示"谁在什么时候建的凭据"。
-- 3) tenant_model_config：平台模型 / 用户自有模型（Key 加密，接口只回掩码）。
-- ============================================================

ALTER TABLE tenant
    ADD COLUMN mode VARCHAR(8) NOT NULL DEFAULT 'FAQ' COMMENT '接入模式：FAQ/BOT/BOTH' AFTER status,
    ADD COLUMN plan_code VARCHAR(32) NULL COMMENT '当前套餐编码' AFTER mode,
    ADD COLUMN owner_user_id BIGINT UNSIGNED NULL COMMENT '归属账号（自助注册的 OWNER）' AFTER plan_code,
    ADD COLUMN trial_ends_at DATETIME(3) NULL COMMENT '试用到期时间' AFTER owner_user_id,
    ADD COLUMN onboarded TINYINT(1) NOT NULL DEFAULT 0 COMMENT '引导向导是否完成' AFTER trial_ends_at;

UPDATE tenant SET mode = 'BOTH' WHERE deleted = 0;

ALTER TABLE tenant_app
    ADD COLUMN remark VARCHAR(255) NULL COMMENT '备注：用途、联系人' AFTER expires_at,
    ADD COLUMN created_by BIGINT UNSIGNED NULL COMMENT '创建人 user_account.id' AFTER remark,
    ADD COLUMN last_used_at DATETIME(3) NULL COMMENT '最近一次签名调用时间' AFTER created_by;

CREATE TABLE tenant_model_config (
    id             BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    tenant_id      BIGINT UNSIGNED NOT NULL,
    source         VARCHAR(16)     NOT NULL COMMENT 'PLATFORM/CUSTOM',
    provider       VARCHAR(32)     NOT NULL DEFAULT 'OPENAI_COMPAT' COMMENT '供应商协议，P0 只支持 OpenAI 兼容',
    base_url       VARCHAR(255)    NOT NULL COMMENT '写到版本段，例如 https://api.openai.com/v1',
    model          VARCHAR(64)     NOT NULL,
    api_key_enc    VARCHAR(512)    NULL COMMENT 'AES-GCM 密文；CUSTOM 必填，PLATFORM 留空表示用平台 Key',
    is_default     TINYINT(1)      NOT NULL DEFAULT 0 COMMENT '同租户只允许一条默认，由应用层保证',
    enabled        TINYINT(1)      NOT NULL DEFAULT 1,
    last_check_at  DATETIME(3)     NULL,
    last_check_ok  TINYINT(1)      NULL,
    last_check_msg VARCHAR(255)    NULL,
    created_at     DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at     DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    created_by     BIGINT UNSIGNED NULL,
    updated_by     BIGINT UNSIGNED NULL,
    deleted        TINYINT(1)      NOT NULL DEFAULT 0,
    PRIMARY KEY (id),
    KEY idx_model_tenant (tenant_id, deleted, enabled)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT ='租户模型配置';
