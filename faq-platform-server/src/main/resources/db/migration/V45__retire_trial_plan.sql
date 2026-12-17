-- 下线试用档：存量 TRIAL 租户一次性迁到 FREE（配额 1,000 次 / 50 万 token / 500 FAQ / 5 QPS），
-- 并清空到期时间，避免旧的到期任务再把租户降一次。可重复执行。
UPDATE tenant
SET plan_code     = 'FREE',
    trial_ends_at = NULL,
    max_faq       = 500,
    max_qps       = 5
WHERE plan_code = 'TRIAL'
  AND deleted = 0;

-- 关联的试用订阅同步结束，月度账单不再按试用口径出账。
UPDATE subscription
SET status = 'EXPIRED',
    end_at = COALESCE(end_at, CURRENT_TIMESTAMP(3))
WHERE plan_code = 'TRIAL'
  AND status = 'TRIAL';

-- 按量付费（PAYG）通过代码侧停止对外售卖与升级入口，存量租户当期结束后由到期任务降为 FREE，
-- 这里不改动存量租户的 plan_code，避免影响其当期用量统计与账单。
