-- 计量切换回填标记：记录某租户某一天从旧统计口径补入新计费表的完成状态。
-- 事件表已有 (tenant_id, trace_id) 唯一键，这里只负责范围与重复执行控制。
CREATE TABLE billing_meter_backfill (
    id          BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    tenant_id   BIGINT UNSIGNED NOT NULL,
    stat_date   DATE            NOT NULL,
    source      VARCHAR(16)     NOT NULL,
    cutoff_at   DATETIME(3)     NULL,
    checksum    VARCHAR(64)     NULL,
    created_at  DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_meter_backfill (tenant_id, stat_date, source),
    KEY idx_meter_backfill_date (stat_date)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '计费计量切换回填标记';
