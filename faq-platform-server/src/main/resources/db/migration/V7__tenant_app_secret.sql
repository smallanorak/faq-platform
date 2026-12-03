-- ============================================================
-- V7：接入应用凭据入库（对应接入评估 P1-1）
-- 说明：
--   1) 新增 app_secret_cipher 存 AES-256-GCM 密文（格式 v1:base64(iv||ciphertext||tag)），
--      主密钥来自环境变量 FAQ_APP_SECRET_KEY（64 位 hex，即 32 字节）。
--   2) 原 app_secret 列保留但改为可空，作为历史明文列：V7 起业务代码不再写入，
--      已存在的明文由运维在配置主密钥后通过平台端 /api/v1/platform/app/{appId} 轮换一次即可转成密文。
--   3) 不新增表：tenant_app 建表时就是「凭据入库」的预留表（V6 已清空演示行）。
-- ============================================================

ALTER TABLE tenant_app
    MODIFY COLUMN app_secret VARCHAR(128) NULL COMMENT '历史明文密钥，V7 起不再写入',
    ADD COLUMN app_secret_cipher VARCHAR(512) NULL COMMENT 'AES-256-GCM 密文，格式 v1:base64(iv||ct||tag)' AFTER app_secret,
    ADD COLUMN secret_rotated_at DATETIME(3) NULL COMMENT '密钥最近一次轮换时间' AFTER app_secret_cipher;
