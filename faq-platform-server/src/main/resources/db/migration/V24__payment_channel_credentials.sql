-- 支付通道配置补齐真实渠道所需字段：
-- gateway_url 指向官方网关或沙箱网关；serial_no 是微信商户证书序列号；
-- private_key_path 是商户私钥 PEM；platform_cert_path 是渠道平台证书/公钥。
-- 密钥正文仍只进 api_key_enc（AES-GCM 密文），路径字段只存挂载卷内的文件名。
ALTER TABLE payment_channel_config
    ADD COLUMN gateway_url VARCHAR(255) NULL COMMENT '渠道网关地址；空表示用内置默认' AFTER notify_url,
    ADD COLUMN serial_no VARCHAR(64) NULL COMMENT '商户证书序列号（微信）' AFTER cert_path,
    ADD COLUMN private_key_path VARCHAR(255) NULL COMMENT '商户私钥 PEM 路径' AFTER serial_no,
    ADD COLUMN platform_cert_path VARCHAR(255) NULL COMMENT '渠道平台证书/公钥路径' AFTER private_key_path;
