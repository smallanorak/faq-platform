-- 短信多通道：按 priority 升序依次尝试，单通道连续失败达阈值自动熔断，
-- 免费额度打满后自动切下一条。应用密钥加密存储，明文只在提交时出现一次。
CREATE TABLE sms_channel (
    id              BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    name            VARCHAR(64)     NOT NULL COMMENT '通道名，如 阿里云-主',
    provider        VARCHAR(32)     NOT NULL COMMENT 'GENERIC_HTTP/ALIYUN/TENCENT',
    endpoint        VARCHAR(255)    NULL COMMENT 'GENERIC_HTTP 必填；云端服务商可空',
    app_key         VARCHAR(128)    NULL,
    app_secret_enc  VARCHAR(1024)   NULL COMMENT 'AES-GCM 密文',
    sign_name       VARCHAR(64)     NULL COMMENT '短信签名',
    template_code   VARCHAR(64)     NULL COMMENT '模板编号',
    template_body   VARCHAR(255)    NULL COMMENT 'GENERIC_HTTP 模板正文，含 {code} 占位',
    ext_json        VARCHAR(1024)   NULL COMMENT '服务商扩展参数',
    priority        INT             NOT NULL DEFAULT 100 COMMENT '越小越先尝试',
    enabled         TINYINT(1)      NOT NULL DEFAULT 1,
    daily_quota     INT             NOT NULL DEFAULT 0 COMMENT '每日额度，0 表示不限',
    used_today      INT             NOT NULL DEFAULT 0,
    used_date       DATE            NULL,
    fail_count      INT             NOT NULL DEFAULT 0 COMMENT '连续失败次数，成功即清零',
    last_error_at   DATETIME(3)     NULL,
    last_error      VARCHAR(512)    NULL,
    remark          VARCHAR(255)    NULL,
    created_at      DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at      DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    created_by      BIGINT UNSIGNED NULL,
    updated_by      BIGINT UNSIGNED NULL,
    deleted         TINYINT(1)      NOT NULL DEFAULT 0,
    PRIMARY KEY (id),
    KEY idx_sms_channel_pick (deleted, enabled, priority)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT ='短信通道';

-- 发送流水：只记结果与错误摘要，不落验证码明文。
CREATE TABLE sms_send_log (
    id            BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    phone_hash    CHAR(64)        NOT NULL,
    scene         VARCHAR(16)     NOT NULL,
    channel_id    BIGINT UNSIGNED NULL,
    provider      VARCHAR(32)     NULL,
    success       TINYINT(1)      NOT NULL DEFAULT 0,
    response_code VARCHAR(64)     NULL,
    error         VARCHAR(512)    NULL,
    ip            VARCHAR(64)     NULL,
    created_at    DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    KEY idx_sms_log_created (created_at),
    KEY idx_sms_log_phone (phone_hash, created_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT ='短信发送流水';
