-- ============================================================
-- V8：接入应用级 QPS 配额 + 凭据过期时间（对应功能缺口「按应用独立配额」「凭据过期」）
-- 说明：
--   1) max_qps：应用级每秒请求上限。0 表示不覆盖，继续按 tenant.max_qps → 配置 defaultQps 回退，
--      因此历史行与配置文件凭据无需改动即可保持原有行为。
--   2) expires_at：凭据过期时间，NULL 表示永不过期。过期后该 appId 视为不可用（401），
--      与「被停用」走同一条判定，不会回落到配置文件里的同名凭据。
-- ============================================================

ALTER TABLE tenant_app
    ADD COLUMN max_qps INT NOT NULL DEFAULT 0 COMMENT '应用级 QPS 上限，0 表示跟随租户配额' AFTER status,
    ADD COLUMN expires_at DATETIME(3) NULL COMMENT '凭据过期时间，NULL 表示永不过期' AFTER max_qps;
