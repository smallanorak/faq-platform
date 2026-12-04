-- FAQ 四态流转的操作人留痕。
--
-- 之前「谁提交、谁发布」只能翻 audit_log：一次状态流转记一条审计，要凑出一条 FAQ 的
-- 完整流转过程得按 faq:{id} 反查再排序，界面上做不了。
-- 这里把最近一次提交/发布的操作人与时间落到主表，详情接口直接带出来。
-- 只记最近一次，历史仍然以 faq_version + audit_log 为准。
ALTER TABLE faq_item
    ADD COLUMN submitted_by VARCHAR(64) NULL COMMENT '最近一次提交审核的操作人（管理令牌 name）',
    ADD COLUMN submitted_at DATETIME(3) NULL COMMENT '最近一次提交审核时间',
    ADD COLUMN published_by VARCHAR(64) NULL COMMENT '最近一次发布的操作人（管理令牌 name）',
    ADD COLUMN published_at DATETIME(3) NULL COMMENT '最近一次发布时间';
