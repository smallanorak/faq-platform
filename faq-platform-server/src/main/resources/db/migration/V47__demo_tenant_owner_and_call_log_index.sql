-- 演示账套补齐归属账号：
-- V44 造 demo 租户时没写 owner_user_id，门户登录能过但 /me 报 TENANT400「账号未绑定租户」。
-- 代码侧已加「owner 找不到就按会话租户 ID 回退」，这里把数据补正，保证两侧口径一致。

UPDATE tenant
SET owner_user_id = 900001
WHERE code = 'demo'
  AND (owner_user_id IS NULL OR owner_user_id = 0);

-- 调用明细列表的常用过滤：租户 + 落库时间、租户 + 来源
CREATE INDEX idx_qa_call_log_tenant_created ON qa_call_log (tenant_id, created_at);
CREATE INDEX idx_qa_call_log_tenant_source ON qa_call_log (tenant_id, source);
