-- ============================================================
-- V3：FAQ 问题指纹唯一约束
-- 目的：并发创建时不再产生重复问题；软删后允许复用同一问题
-- 说明：
--   1) question_hash 扩到 128：软删时改写为 hash + '#' + id，释放唯一键占用
--   2) 唯一索引以 tenant_id 打头，跨租户互不影响
-- ============================================================

ALTER TABLE faq_item
    MODIFY COLUMN question_hash VARCHAR(128) NOT NULL COMMENT '归一化问题的 SHA-256（软删后追加后缀释放唯一性）';

ALTER TABLE faq_item
    ADD UNIQUE KEY uk_tenant_question_hash (tenant_id, question_hash);
