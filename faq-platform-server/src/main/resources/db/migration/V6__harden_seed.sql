-- ============================================================
-- V6：移除演示凭据与演示租户命名（对应自查 A-2）
-- 说明：
--   1) 开放接口鉴权只读 faq.openapi.apps 配置，删除 tenant_app 行不影响本地调用；
--      该表当前无代码引用，是后续"凭据入库"的预留表。
--   2) 租户 1 保留（管理端令牌绑定它），只把 demo 命名改为默认命名，
--      避免生产库里出现"演示租户"这类会误导运营的数据。
--   3) 生产环境必须在 prod profile 下覆盖 FAQ_DEMO_APP_SECRET / FAQ_ADMIN_TOKEN，
--      否则 SecurityBaselineCheck 会拒绝启动（这是特性，不是故障）。
-- ============================================================

DELETE FROM tenant_app WHERE app_id = 'demo-app';

UPDATE tenant SET code = 'default', name = '默认租户' WHERE code = 'demo';
