-- 租户来源标识（2026-12-26）：
-- 1) 新增 tenant.source，取值 SELF 自助注册 / INVITE 邀请开通 / PLATFORM 平台开通 / DEMO 演示账套；
-- 2) 存量回填：演示账套记 DEMO，没有归属账号的记 PLATFORM（平台端开通或验收造数），其余记 SELF；
-- 3) 建索引，后台按来源筛选不走全表扫。
ALTER TABLE tenant
    ADD COLUMN source VARCHAR(16) NOT NULL DEFAULT 'SELF'
        COMMENT '租户来源：SELF 自助注册/INVITE 邀请开通/PLATFORM 平台开通/DEMO 演示账套' AFTER owner_user_id,
    ADD KEY idx_tenant_source (source);

-- 演示账套（V44 写入的 900001 / code=demo）单独标识，避免混进自助注册租户统计。
UPDATE tenant SET source = 'DEMO' WHERE code = 'demo' OR id = 900001;

-- 没有归属账号的租户不可能来自门户自助注册，统一记平台开通。
UPDATE tenant SET source = 'PLATFORM' WHERE owner_user_id IS NULL AND source <> 'DEMO';
