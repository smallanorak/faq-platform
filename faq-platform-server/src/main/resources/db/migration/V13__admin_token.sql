-- V13: 管理端令牌表化
--
-- 背景：令牌原先只写在 faq.admin.tokens（随 jar 外置的 yml），给客户新开一个只读账号
-- 要改配置并重启一次。表化后平台端可在线增删、启停、轮换，变更由本地缓存 TTL
-- （faq.admin.token-cache-ttl，默认 60s）带出生效，多实例最多延迟一个 TTL。
--
-- 只存 SHA-256 摘要，不存明文：拖库拿不到可用令牌，比对时对请求令牌做同样摘要再查。
-- yml 里的令牌降级为「种子」：启动时表里没有同名记录才写入，已有则不动，
-- 避免覆盖线上通过接口做过的启停/删除。
--
-- name 不建唯一索引：逻辑删除后允许用同一个名字重建。重名由应用层在创建时校验，
-- 令牌表规模只有几十行，不值得为它加 (name, deleted) 复合唯一键的复杂度。

CREATE TABLE IF NOT EXISTS admin_token (
    id         BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '主键',
    name       VARCHAR(64)     NOT NULL COMMENT '令牌名，写入审计 operator',
    token_hash CHAR(64)        NOT NULL COMMENT 'SHA-256(token) 小写十六进制',
    tenant_id  BIGINT UNSIGNED NULL COMMENT '绑定租户；为空表示未绑定，鉴权时直接拒绝',
    role       VARCHAR(16)     NOT NULL DEFAULT 'TENANT_ADMIN' COMMENT 'TENANT_ADMIN / READONLY',
    enabled    TINYINT(1)      NOT NULL DEFAULT 1 COMMENT '1 启用，0 停用（停用立即在下一个 TTL 生效）',
    remark     VARCHAR(255)    NULL COMMENT '备注：发给谁、用途、有效期',
    created_at TIMESTAMP(3)    NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at TIMESTAMP(3)    NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    deleted    TINYINT(1)      NOT NULL DEFAULT 0 COMMENT '逻辑删除，保留行便于追溯',
    PRIMARY KEY (id),
    KEY idx_admin_token_name (name),
    KEY idx_admin_token_hash (token_hash),
    KEY idx_admin_token_tenant (tenant_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '管理端令牌';
