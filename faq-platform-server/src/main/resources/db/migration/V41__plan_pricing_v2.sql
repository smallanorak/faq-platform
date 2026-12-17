-- 定价口径重构（2026-12-17）：
-- 1) token 超额单位由「分/千 token」改为「分/百万 token」，单价 400 分（4 元/百万）；
-- 2) 自有模型全档放开，PRO 改用凭据数、审计导出、SLA 与私有化授权区分；
-- 3) 新增平台稳定档开关与倍率（200 = 2 倍），只在 BASIC/PRO 开放；
-- 4) TRIAL 与 PAYG 下线，行保留（历史单据与存量租户仍引用 code），状态置 DISABLED。

ALTER TABLE plan
    ADD COLUMN allow_stable_model TINYINT(1) NOT NULL DEFAULT 0 COMMENT '是否开放平台稳定档模型' AFTER allow_custom_model,
    ADD COLUMN stable_token_multiplier INT NOT NULL DEFAULT 200 COMMENT '稳定档 token 计价倍率（百分数，200=2 倍）' AFTER allow_stable_model;

ALTER TABLE plan
    MODIFY COLUMN overage_tokens_cent BIGINT NOT NULL DEFAULT 0 COMMENT '每 100 万 token 超额单价（分）';

-- 自有模型全档放开：FREE 限 1 个 Key，由应用层控制凭据条数。
UPDATE plan SET allow_custom_model = 1 WHERE deleted = 0;

-- 免费版：1,000 次 / 50 万 token / 500 FAQ / 5 QPS，无到期时间；超额直接拒绝升级，不计费。
UPDATE plan
SET included_calls      = 1000,
    included_tokens     = 500000,
    overage_calls_cent  = 0,
    overage_tokens_cent = 0,
    max_qps             = 5,
    max_faq             = 500,
    allow_stable_model  = 0,
    trial_days          = 0,
    billing_mode        = 'TIME',
    period              = 'MONTH',
    sort_no             = 20
WHERE code = 'FREE';

-- 基础版：99 元，20,000 次 / 200 万 token，超出按 150 分/千次 + 400 分/百万 token。
UPDATE plan
SET billing_mode          = 'TIME',
    period                = 'MONTH',
    price_cent            = 9900,
    included_calls        = 20000,
    included_tokens       = 2000000,
    overage_calls_cent    = 150,
    overage_tokens_cent   = 400,
    max_qps               = 30,
    max_faq               = 5000,
    allow_custom_model    = 1,
    allow_stable_model    = 1,
    stable_token_multiplier = 200,
    trial_days            = 0,
    sort_no               = 30
WHERE code = 'BASIC';

-- 专业版：399 元，100,000 次 / 1,000 万 token，超出按 120 分/千次 + 400 分/百万 token。
UPDATE plan
SET billing_mode          = 'TIME',
    period                = 'MONTH',
    price_cent            = 39900,
    included_calls        = 100000,
    included_tokens       = 10000000,
    overage_calls_cent    = 120,
    overage_tokens_cent   = 400,
    max_qps               = 50,
    max_faq               = 20000,
    allow_custom_model    = 1,
    allow_stable_model    = 1,
    stable_token_multiplier = 200,
    trial_days            = 0,
    sort_no               = 40
WHERE code = 'PRO';

-- 下线条目：不再对外售卖，也不允许被新注册或升级选中。
UPDATE plan SET status = 'DISABLED', sort_no = 90 WHERE code IN ('TRIAL', 'PAYG');
