-- ============================================================
-- V5：问答统计按日聚合，避免概览接口全表扫明细
-- ============================================================

CREATE TABLE qa_stat_daily (
    id                BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    tenant_id         BIGINT UNSIGNED NOT NULL COMMENT '租户ID',
    stat_date         DATE            NOT NULL COMMENT '统计日期（服务器时区）',
    total             BIGINT          NOT NULL DEFAULT 0 COMMENT '请求总数',
    faq_hits          BIGINT          NOT NULL DEFAULT 0 COMMENT 'FAQ 命中',
    fallbacks         BIGINT          NOT NULL DEFAULT 0 COMMENT '兜底',
    generated_count   BIGINT          NOT NULL DEFAULT 0 COMMENT '生成',
    rejected          BIGINT          NOT NULL DEFAULT 0 COMMENT '被安全策略拒绝',
    cost_ms_sum       BIGINT          NOT NULL DEFAULT 0 COMMENT '耗时合计，用于算均值',
    negative_feedback BIGINT          NOT NULL DEFAULT 0 COMMENT '负反馈数',
    updated_at        DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_tenant_date (tenant_id, stat_date)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT ='问答统计日聚合';
