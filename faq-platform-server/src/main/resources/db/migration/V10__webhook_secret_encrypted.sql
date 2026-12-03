-- V10: WebHook 签名密钥改为 AES-256-GCM 密文存储
--
-- 密文格式 v1:base64(iv || ciphertext || tag)，128 字符明文加密后约 212 字符，
-- 原 VARCHAR(128) 放不下，这里扩到 512（按最长 128 明文预留四倍余量）。
-- 历史明文行不强制迁移：读取侧按 v1: 前缀判断，能解就解、解不开按不可用处理。

ALTER TABLE tenant_webhook
    MODIFY COLUMN secret VARCHAR(512) NOT NULL COMMENT 'HMAC-SHA256 签名密钥（AES-256-GCM 密文，v1: 前缀）';
