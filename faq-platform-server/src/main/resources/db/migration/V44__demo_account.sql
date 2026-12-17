-- 演示账号与真实准入隔离：
-- 1) login_name 支持非手机号登录（演示账号 demo 用）；
-- 2) demo 标记：为 1 的账号在门户口只读，写请求一律拒绝；
-- 3) register_ip：同 IP 每日注册数限流，防刷免费额度；
-- 4) tenant.model_tier：租户当前使用的模型档位（BASIC/STABLE/CUSTOM）。

ALTER TABLE user_account
    ADD COLUMN login_name  VARCHAR(64) NULL COMMENT '登录名，演示账号用；普通账号为空，走手机号' AFTER nickname,
    ADD COLUMN demo        TINYINT(1)  NOT NULL DEFAULT 0 COMMENT '演示账号：只读，不可改密/升级/删租户' AFTER status,
    ADD COLUMN register_ip VARCHAR(64) NULL COMMENT '注册来源 IP，用于同 IP 注册限流' AFTER register_src,
    ADD UNIQUE KEY uk_user_login_name (login_name);

ALTER TABLE tenant
    ADD COLUMN model_tier VARCHAR(16) NOT NULL DEFAULT 'BASIC' COMMENT 'BASIC/STABLE/CUSTOM' AFTER plan_code;

-- 演示租户与演示账号：口令 Demo@2026（PBKDF2-HMAC-SHA256，310000 轮）。
INSERT INTO tenant (id, code, name, isolation, status, max_faq, max_qps, mode, plan_code, model_tier, onboarded, deleted)
SELECT 900001, 'demo', 'FAQ 演示账套', 'ROW', 'ENABLED', 500, 5, 'BOTH', 'FREE', 'BASIC', 1, 0
FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM tenant WHERE code = 'demo');

INSERT INTO user_account (id, phone_hash, phone_masked, password_hash, nickname, login_name, status, demo, register_src, deleted)
SELECT 900001,
       '0000000000000000000000000000000000000000000000000000000000000001',
       '000****0000',
       'pbkdf2$310000$8sktyOfxP4jivaKB1mjOYA==$lP2BbxC9Yaru9gMwIg7F/FC8i+xc2thFPvrrCzlHf68=',
       '演示账号',
       'demo',
       'ACTIVE',
       1,
       'PASSWORD',
       0
FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM user_account WHERE login_name = 'demo');

INSERT IGNORE INTO user_tenant (user_id, tenant_id, role, deleted)
SELECT 900001, 900001, 'OWNER', 0
FROM DUAL
WHERE EXISTS (SELECT 1 FROM tenant WHERE id = 900001 AND code = 'demo');

-- 演示数据：问答围绕本产品自身，便于访客立刻看懂产品形态。
INSERT INTO faq_item (tenant_id, question, question_hash, answer, answer_type, status, weight, version, deleted)
SELECT 900001, q.question, SHA2(q.question, 256), q.answer, 'TEXT', 'PUBLISHED', 100, 1, 0
FROM (
    SELECT 'FAQ 中台能接入到哪些系统？' AS question,
           '通过开放 API 与签名鉴权接入任意业务系统：网站、App、企业 IM、客服工作台都可以。接入方只需拿到 appId / appSecret，按签名规范调用问答接口即可。' AS answer
    UNION ALL SELECT '没有大模型也能用吗？', '可以。FAQ 命中时直接返回标准答案，零 token 成本；未命中时再按配置调用大模型生成，也可以完全关闭生成能力。'
    UNION ALL SELECT '问答延迟大概多少？', 'FAQ 召回为纯检索路径，通常在几十毫秒内返回；走大模型生成的回答受模型侧耗时影响，一般在 1 至 3 秒。'
    UNION ALL SELECT '支持多租户隔离吗？', '支持。所有数据表都带 tenant_id，检索、计费、审计全部按租户隔离，租户之间不可互访。'
    UNION ALL SELECT '能用自己的大模型 Key 吗？', '可以。所有套餐都允许配置自有模型，token 只统计不收费，账单只计算调用次数与容量。'
    UNION ALL SELECT '知识库来源支持哪些？', '支持手工录入、Excel / CSV 批量导入、文档导入；导入后按分类、标签与权重参与检索排序。'
    UNION ALL SELECT '超额了会怎样？', '免费版超额直接拒绝生成并提示升级，FAQ 召回不受影响；付费版超额按单价计费，账单在用量页可查。'
    UNION ALL SELECT '数据可以私有化部署吗？', '可以。项目为开源实现，支持 Docker Compose 一键起全套；专业版提供私有化授权与升级支持。'
) AS q
WHERE NOT EXISTS (SELECT 1 FROM faq_item WHERE tenant_id = 900001 AND deleted = 0);
