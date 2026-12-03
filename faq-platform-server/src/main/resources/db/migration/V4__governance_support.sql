-- ============================================================
-- V4：审核流 / 版本快照 / 反馈闭环 / 审计查询所需的结构调整
-- ============================================================

-- 反馈关联到具体 FAQ，支撑「待优化问题池」
ALTER TABLE faq_feedback
    ADD COLUMN faq_id BIGINT UNSIGNED NULL COMMENT '命中的 FAQ，未命中为空' AFTER trace_id;

ALTER TABLE faq_feedback
    ADD KEY idx_tenant_faq (tenant_id, faq_id);

-- 增量索引同步与版本过期清扫的辅助索引
ALTER TABLE faq_item
    ADD KEY idx_tenant_updated (tenant_id, updated_at);

-- 审计按动作查询
ALTER TABLE audit_log
    ADD KEY idx_tenant_action (tenant_id, action, created_at);

-- 操作人从用户主键改为可读标识（管理端令牌 / 开放平台 appId），便于审计直接展示
ALTER TABLE faq_version
    MODIFY COLUMN created_by VARCHAR(64) NULL COMMENT '操作人标识';
