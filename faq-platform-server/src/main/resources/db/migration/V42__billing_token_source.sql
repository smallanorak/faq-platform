-- 计量口径拆分：区分平台保底 token、平台稳定 token、自有模型 token。
-- 计费只对前两者计价，自有模型 token 只统计不计费（用量页需要分开展示）。
ALTER TABLE billing_meter_event
    ADD COLUMN model_tier VARCHAR(16) NOT NULL DEFAULT 'BASIC' COMMENT 'BASIC/STABLE/CUSTOM' AFTER calls;

ALTER TABLE billing_meter_daily
    ADD COLUMN platform_tokens BIGINT NOT NULL DEFAULT 0 COMMENT '平台保底档 token' AFTER completion_tokens,
    ADD COLUMN stable_tokens   BIGINT NOT NULL DEFAULT 0 COMMENT '平台稳定档 token' AFTER platform_tokens,
    ADD COLUMN custom_tokens   BIGINT NOT NULL DEFAULT 0 COMMENT '自有模型 token，只统计不计费' AFTER stable_tokens;

-- 历史数据全部发生在拆分之前，统一按平台保底档回填。
UPDATE billing_meter_daily
SET platform_tokens = prompt_tokens + completion_tokens
WHERE platform_tokens = 0 AND (prompt_tokens + completion_tokens) > 0;
