-- ============================================================
-- V19：账号与会话（自助门户）
--
-- 背景：在此之前管理端身份只有 admin_token（运维签发、绑单一租户），
-- 没有"人"的概念。自助门户需要账号、密码、短信验证码与登录会话。
--
-- 约定：
--   1) 平台级表，不带 tenant_id；账号与租户是多对多（P0 一人一租户，结构预留）
--   2) 手机号不存明文：phone_hash 做唯一键与登录检索，phone_enc 存密文用于回显
--   3) 会话只存 SHA-256 摘要，与 admin_token 同一套心智：拖库拿不到可用令牌
-- ============================================================

CREATE TABLE user_account (
    id            BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '账号ID',
    phone_hash    CHAR(64)        NOT NULL COMMENT 'HMAC-SHA256(手机号)，带服务端 pepper',
    phone_enc     VARCHAR(255)    NULL COMMENT 'AES-GCM 密文，用于回显与找回',
    phone_masked  VARCHAR(20)     NULL COMMENT '138****8000',
    email         VARCHAR(128)    NULL COMMENT '邮箱，P1 用于登录与通知',
    password_hash VARCHAR(255)    NULL COMMENT 'PBKDF2 自描述格式：pbkdf2$iter$salt$hash；纯短信注册可为空',
    nickname      VARCHAR(64)     NULL,
    status        VARCHAR(16)     NOT NULL DEFAULT 'ACTIVE' COMMENT 'ACTIVE/LOCKED/DISABLED',
    failed_count  INT             NOT NULL DEFAULT 0 COMMENT '连续登录失败次数',
    locked_until  DATETIME(3)     NULL COMMENT '锁定截止时间',
    last_login_at DATETIME(3)     NULL,
    register_src  VARCHAR(16)     NOT NULL DEFAULT 'SMS' COMMENT 'SMS/PASSWORD',
    created_at    DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at    DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    deleted       TINYINT(1)      NOT NULL DEFAULT 0,
    PRIMARY KEY (id),
    UNIQUE KEY uk_user_phone (phone_hash),
    KEY idx_user_email (email)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT ='门户账号';

CREATE TABLE user_tenant (
    id         BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    user_id    BIGINT UNSIGNED NOT NULL COMMENT '账号ID',
    tenant_id  BIGINT UNSIGNED NOT NULL COMMENT '租户ID',
    role       VARCHAR(16)     NOT NULL DEFAULT 'OWNER' COMMENT 'OWNER/ADMIN/MEMBER',
    created_at DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    deleted    TINYINT(1)      NOT NULL DEFAULT 0,
    PRIMARY KEY (id),
    UNIQUE KEY uk_user_tenant (user_id, tenant_id),
    KEY idx_ut_tenant (tenant_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT ='账号与租户关系';

CREATE TABLE user_session (
    id           BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    user_id      BIGINT UNSIGNED NOT NULL,
    tenant_id    BIGINT UNSIGNED NOT NULL COMMENT '登录时选定的主租户',
    token_hash   CHAR(64)        NOT NULL COMMENT 'SHA-256(session token)',
    ip           VARCHAR(64)     NULL,
    user_agent   VARCHAR(255)    NULL,
    expires_at   DATETIME(3)     NOT NULL,
    last_seen_at DATETIME(3)     NULL COMMENT '上次续期时间，避免每请求都写库',
    revoked      TINYINT(1)      NOT NULL DEFAULT 0,
    created_at   DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_session_token (token_hash),
    KEY idx_session_user (user_id, revoked)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT ='门户登录会话';

CREATE TABLE sms_code (
    id         BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    phone_hash CHAR(64)        NOT NULL,
    scene      VARCHAR(16)     NOT NULL COMMENT 'REGISTER/LOGIN/RESET/BIND',
    code_hash  CHAR(64)        NOT NULL COMMENT 'SHA-256(phoneHash:code)',
    expires_at DATETIME(3)     NOT NULL,
    used       TINYINT(1)      NOT NULL DEFAULT 0,
    attempts   INT             NOT NULL DEFAULT 0 COMMENT '校验失败次数，达上限即作废',
    ip         VARCHAR(64)     NULL,
    created_at DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    KEY idx_sms_lookup (phone_hash, scene, created_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT ='短信验证码';

CREATE TABLE user_login_log (
    id          BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    user_id     BIGINT UNSIGNED NULL COMMENT '账号不存在时为空，仅留手机号掩码',
    phone_masked VARCHAR(20)    NULL,
    ip          VARCHAR(64)     NULL,
    user_agent  VARCHAR(255)    NULL,
    result      VARCHAR(16)     NOT NULL COMMENT 'SUCCESS/BAD_CREDENTIALS/LOCKED/DISABLED',
    created_at  DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    KEY idx_login_user_time (user_id, created_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT ='门户登录日志';
