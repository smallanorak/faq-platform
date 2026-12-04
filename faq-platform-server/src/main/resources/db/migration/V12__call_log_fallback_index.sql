-- V12: 反馈待办（未命中问题聚合）补复合索引
--
-- FeedbackTodoQuery.missed 的过滤条件是 tenant_id + created_at 范围 + source = 'FALLBACK'，
-- 然后 GROUP BY question。原有 idx_tenant_time(tenant_id, created_at) 只覆盖前两个条件，
-- source 必须回表逐行判断：单租户 4 万行 / 全表 20 万行时优化器直接选全表扫描。
--
-- 实测（20 万行 qa_call_log，单租户 4 万行，30 天窗口，2031 条 FALLBACK）：
--   加索引前：Table scan 200140 行，71.4ms
--   加索引后：Index range scan 2031 行，8.3ms
--
-- 写放大很小（每次问答多维护一个二级索引），换来的是低频管理端查询从 70ms 级降到 10ms 级。
-- 保留 idx_tenant_time：不带 source 条件的时间窗查询仍需要它。

ALTER TABLE qa_call_log
    ADD KEY idx_call_fallback (tenant_id, source, created_at);
