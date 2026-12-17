-- 演示账套补录「定价与准入」相关问答：
-- 本轮改造把套餐收为四档（演示只读 / FREE / BASIC / PRO）、token 单位改百万、
-- 自有模型全档放开且只统计不计费、平台模型分保底与稳定两档、真实注册改短信验证码。
-- 这些是访客最容易问错的地方，直接写进演示知识库，避免演示时答不上来。

INSERT INTO faq_item (tenant_id, question, question_hash, answer, answer_type, status, weight, version, deleted)
SELECT 900001, q.question, SHA2(q.question, 256), q.answer, 'TEXT', 'PUBLISHED', 100, 1, 0
FROM (
    SELECT '现在有哪几档套餐？' AS question,
           '四档：演示账套只读、免费版（注册即用，每月 1,000 次调用 / 50 万 token / 500 条 FAQ / 5 QPS）、基础版 99 元每月（20,000 次 / 200 万 token）、专业版 399 元每月（100,000 次 / 1,000 万 token）。试用档与按量付费已下线。' AS answer
    UNION ALL SELECT 'token 超额怎么计价？', '统一按 400 分/百万 token 计，即 4 元/百万 token；调用次数超额按 150 分/千次（基础版）、120 分/千次（专业版）计。免费版不产生超额账单，超额直接拒绝生成并提示升级。'
    UNION ALL SELECT '用自己的模型 Key 还收费吗？', '不收 token 费用。自有模型全档开放，免费版限 1 个 Key；自填 Base URL 与 Key 后，token 只统计不进账单，用量页会单独列出，账单只算调用次数与容量。'
    UNION ALL SELECT '平台模型有两档，差在哪？', '保底档共享通道，token 按 1:1 计入套餐额度；稳定档独立通道优先调度，token 按 2 倍计入额度（单价不变），适合对稳定性敏感的场景。两档都在模型设置里切换。'
    UNION ALL SELECT '演示账号能做什么？', '演示账号 demo / Demo@2026 只读，可以浏览 FAQ、用量、账单与模型配置，不能新增修改删除任何数据，也不能改密或升级套餐；注册自己的账号后功能全开。'
    UNION ALL SELECT '注册为什么要短信验证码？', '真实账套必须短信验证，防止脚本批量注册刷免费额度；同一 IP 每天最多注册 2 个账号。短信通道由平台在管理台配置多条，一条失败自动切下一条，未配置时注册入口会明确提示短信不可用。'
    UNION ALL SELECT '免费额度用完了怎么办？', '升级到基础版或专业版即可继续生成；免费版的 FAQ 召回不受额度限制，只有大模型生成会被拦截，历史数据与配置都保留。'
) AS q
WHERE NOT EXISTS (
    SELECT 1 FROM faq_item f WHERE f.tenant_id = 900001 AND f.question_hash = SHA2(q.question, 256)
);
