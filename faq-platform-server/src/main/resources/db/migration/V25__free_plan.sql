-- ============================================================
-- V25：免费档
--
-- 试用到期不删数据，降到这里：每月 100 次生成、1 万 token、3 QPS、200 条 FAQ。
-- FAQ 召回不受限，超出额度只降级“生成”，引导用户升级而不是直接断服。
-- ============================================================

INSERT INTO plan (code, name, billing_mode, price_cent, period, included_calls, included_tokens,
                  overage_calls_cent, overage_tokens_cent, max_qps, max_faq, allow_custom_model,
                  trial_days, status, sort_no)
VALUES ('FREE', '免费版', 'TIME', 0, 'MONTH', 100, 10000, 0, 0, 3, 200, 0, 0, 'ENABLED', 5);
