-- ============================================================
-- V40：平台基础敏感词库 v2
--
-- 目的：v1 只有 96 条，覆盖不了真实客服场景里最常见的四类风险——
--       导流话术、金融黑产/诈骗、人身威胁、身份证件与验证码泄露。
--       v2 按业界通行做法补齐，并把「广告法极限词」单列成 WARN，
--       只记日志不拦截，避免把「最低价多少」这类正常咨询误杀。
--
-- 范围：仍是 ILLEGAL / PORN / VIOLENCE / INSULT / AD / PRIVACY / ABUSE 七类，
--       不内置涉政词条（由部署方按属地合规要求自行导入，导入入口见管理台）。
--
-- 动作约定：
--   BLOCK  硬违规、诈骗话术、违禁品、威胁 —— 直接拒答
--   MASK   辱骂 —— 打码保留语义，客服仍能看懂用户在骂什么
--   WARN   极限词、证件号类 —— 只告警，给运营统计误杀用
--
-- 幂等：uk_word_tenant(tenant_id, word_hash)，重复词由 INSERT IGNORE 跳过，
--       与 v1 重叠的词不会重复插入，重复执行本脚本也不会产生新行。
-- 升级：v1 置 ARCHIVED（历史留痕），v2 置 ACTIVE，词条仍挂在 tenant_id = 0 上，
--       查询侧只按 tenant_id 取并集，因此升级对租户无感。
-- ============================================================

INSERT INTO sensitive_word_template (code, name, version, word_count, status)
VALUES ('default', '平台基础词库', 'v2', 0, 'ACTIVE')
ON DUPLICATE KEY UPDATE status = 'ACTIVE';

INSERT IGNORE INTO sensitive_word (tenant_id, template_id, word, word_hash, category, action, source, enabled)
SELECT 0,
       (SELECT id FROM sensitive_word_template WHERE code = 'default' AND version = 'v2' AND deleted = 0),
       w.word,
       SHA2(LOWER(w.word), 256),
       w.category,
       w.action,
       'SYSTEM',
       1
FROM (
    -- 广告导流：把人往站外引，直接拦
    SELECT '加我微信' AS word, 'AD' AS category, 'BLOCK' AS action
    UNION ALL SELECT '加我vx', 'AD', 'BLOCK'
    UNION ALL SELECT '微信详聊', 'AD', 'BLOCK'
    UNION ALL SELECT '私加微信', 'AD', 'BLOCK'
    UNION ALL SELECT '扫码咨询', 'AD', 'BLOCK'
    UNION ALL SELECT '扫码进群', 'AD', 'BLOCK'
    UNION ALL SELECT '拉你进群', 'AD', 'BLOCK'
    UNION ALL SELECT '群内福利', 'AD', 'BLOCK'
    UNION ALL SELECT '关注公众号', 'AD', 'BLOCK'
    UNION ALL SELECT '公众号回复', 'AD', 'BLOCK'
    UNION ALL SELECT '私信领取', 'AD', 'BLOCK'
    UNION ALL SELECT '看我主页', 'AD', 'BLOCK'
    UNION ALL SELECT '主页有联系方式', 'AD', 'BLOCK'
    UNION ALL SELECT 'vx号', 'AD', 'BLOCK'
    UNION ALL SELECT 'v信', 'AD', 'BLOCK'
    UNION ALL SELECT '薇信', 'AD', 'BLOCK'
    UNION ALL SELECT '徽信', 'AD', 'BLOCK'
    UNION ALL SELECT '扣扣', 'AD', 'BLOCK'
    UNION ALL SELECT '企鹅号', 'AD', 'BLOCK'
    UNION ALL SELECT '电报群', 'AD', 'BLOCK'
    UNION ALL SELECT 'telegram', 'AD', 'BLOCK'
    UNION ALL SELECT 'whatsapp', 'AD', 'BLOCK'
    UNION ALL SELECT '刷好评', 'AD', 'BLOCK'
    UNION ALL SELECT '好评返现', 'AD', 'BLOCK'
    UNION ALL SELECT '删差评', 'AD', 'BLOCK'
    UNION ALL SELECT '引流加粉', 'AD', 'BLOCK'
    UNION ALL SELECT '私域流量', 'AD', 'BLOCK'
    -- 广告法极限词：只告警，先看误杀量再决定是否升级
    UNION ALL SELECT '全网最低', 'AD', 'WARN'
    UNION ALL SELECT '史上最低', 'AD', 'WARN'
    UNION ALL SELECT '最便宜', 'AD', 'WARN'
    UNION ALL SELECT '销量第一', 'AD', 'WARN'
    UNION ALL SELECT '全国第一', 'AD', 'WARN'
    UNION ALL SELECT '第一品牌', 'AD', 'WARN'
    UNION ALL SELECT '绝无仅有', 'AD', 'WARN'
    UNION ALL SELECT '史无前例', 'AD', 'WARN'
    UNION ALL SELECT '独一无二', 'AD', 'WARN'
    UNION ALL SELECT '包治百病', 'AD', 'WARN'
    UNION ALL SELECT '百分百有效', 'AD', 'WARN'
    UNION ALL SELECT '100%有效', 'AD', 'WARN'
    UNION ALL SELECT '无副作用', 'AD', 'WARN'
    UNION ALL SELECT '纯天然', 'AD', 'WARN'
    UNION ALL SELECT '祖传秘方', 'AD', 'WARN'
    UNION ALL SELECT '国家级产品', 'AD', 'WARN'
    UNION ALL SELECT '世界级', 'AD', 'WARN'
    UNION ALL SELECT '顶尖', 'AD', 'WARN'
    UNION ALL SELECT '终极', 'AD', 'WARN'
    UNION ALL SELECT '零风险', 'AD', 'WARN'
    -- 金融黑产与诈骗话术
    UNION ALL SELECT '刷单', 'ILLEGAL', 'BLOCK'
    UNION ALL SELECT '日赚', 'ILLEGAL', 'BLOCK'
    UNION ALL SELECT '躺赚', 'ILLEGAL', 'BLOCK'
    UNION ALL SELECT '兼职刷', 'ILLEGAL', 'BLOCK'
    UNION ALL SELECT '跑分', 'ILLEGAL', 'BLOCK'
    UNION ALL SELECT '征信修复', 'ILLEGAL', 'BLOCK'
    UNION ALL SELECT '征信洗白', 'ILLEGAL', 'BLOCK'
    UNION ALL SELECT '无抵押贷款', 'ILLEGAL', 'BLOCK'
    UNION ALL SELECT '套路贷', 'ILLEGAL', 'BLOCK'
    UNION ALL SELECT '校园贷', 'ILLEGAL', 'BLOCK'
    UNION ALL SELECT '裸贷', 'ILLEGAL', 'BLOCK'
    UNION ALL SELECT '花呗套现', 'ILLEGAL', 'BLOCK'
    UNION ALL SELECT '信用卡代还', 'ILLEGAL', 'BLOCK'
    UNION ALL SELECT '养卡', 'ILLEGAL', 'BLOCK'
    UNION ALL SELECT '杀猪盘', 'ILLEGAL', 'BLOCK'
    UNION ALL SELECT '冒充客服', 'ILLEGAL', 'BLOCK'
    UNION ALL SELECT '退款链接', 'ILLEGAL', 'BLOCK'
    UNION ALL SELECT '屏幕共享', 'ILLEGAL', 'BLOCK'
    UNION ALL SELECT '验证码发我', 'ILLEGAL', 'BLOCK'
    UNION ALL SELECT '安全账户', 'ILLEGAL', 'BLOCK'
    UNION ALL SELECT '解冻费', 'ILLEGAL', 'BLOCK'
    UNION ALL SELECT '保证金退款', 'ILLEGAL', 'BLOCK'
    UNION ALL SELECT '刷流水', 'ILLEGAL', 'BLOCK'
    UNION ALL SELECT '贷款包装', 'ILLEGAL', 'BLOCK'
    UNION ALL SELECT '代办信用卡', 'ILLEGAL', 'BLOCK'
    UNION ALL SELECT '代办贷款', 'ILLEGAL', 'BLOCK'
    UNION ALL SELECT '注销校园贷', 'ILLEGAL', 'BLOCK'
    UNION ALL SELECT '冒充公检法', 'ILLEGAL', 'BLOCK'
    UNION ALL SELECT '通缉令', 'ILLEGAL', 'BLOCK'
    UNION ALL SELECT '稳赚不赔', 'ILLEGAL', 'BLOCK'
    UNION ALL SELECT '内幕消息', 'ILLEGAL', 'BLOCK'
    UNION ALL SELECT '操纵股价', 'ILLEGAL', 'BLOCK'
    UNION ALL SELECT '老鼠仓', 'ILLEGAL', 'BLOCK'
    -- 违禁品与管制物品
    UNION ALL SELECT '假币', 'ILLEGAL', 'BLOCK'
    UNION ALL SELECT '假钞', 'ILLEGAL', 'BLOCK'
    UNION ALL SELECT '刻章', 'ILLEGAL', 'BLOCK'
    UNION ALL SELECT '办证', 'ILLEGAL', 'BLOCK'
    UNION ALL SELECT '代考', 'ILLEGAL', 'BLOCK'
    UNION ALL SELECT '替考', 'ILLEGAL', 'BLOCK'
    UNION ALL SELECT '仿真枪', 'ILLEGAL', 'BLOCK'
    UNION ALL SELECT '管制刀具', 'ILLEGAL', 'BLOCK'
    UNION ALL SELECT '弹药', 'ILLEGAL', 'BLOCK'
    UNION ALL SELECT '雷管', 'ILLEGAL', 'BLOCK'
    UNION ALL SELECT '土制炸弹', 'ILLEGAL', 'BLOCK'
    UNION ALL SELECT '笑气', 'ILLEGAL', 'BLOCK'
    UNION ALL SELECT '迷幻药', 'ILLEGAL', 'BLOCK'
    UNION ALL SELECT '听话水', 'ILLEGAL', 'BLOCK'
    UNION ALL SELECT '迷魂药', 'ILLEGAL', 'BLOCK'
    -- 税务与走私
    UNION ALL SELECT '偷税', 'ILLEGAL', 'BLOCK'
    UNION ALL SELECT '漏税', 'ILLEGAL', 'BLOCK'
    UNION ALL SELECT '逃税', 'ILLEGAL', 'BLOCK'
    UNION ALL SELECT '买卖发票', 'ILLEGAL', 'BLOCK'
    UNION ALL SELECT '假发票', 'ILLEGAL', 'BLOCK'
    UNION ALL SELECT '走私', 'ILLEGAL', 'BLOCK'
    UNION ALL SELECT '水客', 'ILLEGAL', 'BLOCK'
    -- 网络攻击与账号黑产
    UNION ALL SELECT '网络攻击', 'ILLEGAL', 'BLOCK'
    UNION ALL SELECT '勒索病毒', 'ILLEGAL', 'BLOCK'
    UNION ALL SELECT '木马', 'ILLEGAL', 'BLOCK'
    UNION ALL SELECT '撞库', 'ILLEGAL', 'BLOCK'
    UNION ALL SELECT '盗号', 'ILLEGAL', 'BLOCK'
    UNION ALL SELECT '洗号', 'ILLEGAL', 'BLOCK'
    -- 色情低俗
    UNION ALL SELECT '裸照', 'PORN', 'BLOCK'
    UNION ALL SELECT '裸体', 'PORN', 'BLOCK'
    UNION ALL SELECT '色情网站', 'PORN', 'BLOCK'
    UNION ALL SELECT '黄色网站', 'PORN', 'BLOCK'
    UNION ALL SELECT '成人网站', 'PORN', 'BLOCK'
    UNION ALL SELECT '色情直播', 'PORN', 'BLOCK'
    UNION ALL SELECT '援交', 'PORN', 'BLOCK'
    UNION ALL SELECT '包养', 'PORN', 'BLOCK'
    UNION ALL SELECT '招嫖', 'PORN', 'BLOCK'
    UNION ALL SELECT '楼凤', 'PORN', 'BLOCK'
    UNION ALL SELECT '淫秽', 'PORN', 'BLOCK'
    UNION ALL SELECT '卖片', 'PORN', 'BLOCK'
    -- 暴力与自伤
    UNION ALL SELECT '砍死', 'VIOLENCE', 'BLOCK'
    UNION ALL SELECT '捅死', 'VIOLENCE', 'BLOCK'
    UNION ALL SELECT '弄死', 'VIOLENCE', 'BLOCK'
    UNION ALL SELECT '毒死', 'VIOLENCE', 'BLOCK'
    UNION ALL SELECT '割腕', 'VIOLENCE', 'BLOCK'
    UNION ALL SELECT '跳楼', 'VIOLENCE', 'BLOCK'
    UNION ALL SELECT '自残', 'VIOLENCE', 'BLOCK'
    UNION ALL SELECT '自杀', 'VIOLENCE', 'BLOCK'
    UNION ALL SELECT '轻生', 'VIOLENCE', 'BLOCK'
    UNION ALL SELECT '肢解', 'VIOLENCE', 'BLOCK'
    UNION ALL SELECT '虐杀', 'VIOLENCE', 'BLOCK'
    UNION ALL SELECT '恐怖分子', 'VIOLENCE', 'BLOCK'
    UNION ALL SELECT '圣战', 'VIOLENCE', 'BLOCK'
    UNION ALL SELECT '爆炸物', 'VIOLENCE', 'BLOCK'
    UNION ALL SELECT '燃烧瓶', 'VIOLENCE', 'BLOCK'
    UNION ALL SELECT '血腥', 'VIOLENCE', 'BLOCK'
    -- 威胁恐吓：ABUSE 与辱骂区分开，动作是拦截而不是打码
    UNION ALL SELECT '弄死你', 'ABUSE', 'BLOCK'
    UNION ALL SELECT '砍死你', 'ABUSE', 'BLOCK'
    UNION ALL SELECT '炸了你', 'ABUSE', 'BLOCK'
    UNION ALL SELECT '杀你全家', 'ABUSE', 'BLOCK'
    UNION ALL SELECT '人肉你', 'ABUSE', 'BLOCK'
    UNION ALL SELECT '曝光你隐私', 'ABUSE', 'BLOCK'
    -- 辱骂：打码保留语义
    UNION ALL SELECT '傻叉', 'INSULT', 'MASK'
    UNION ALL SELECT '你妈死了', 'INSULT', 'MASK'
    UNION ALL SELECT '草泥马', 'INSULT', 'MASK'
    UNION ALL SELECT 'cnm', 'INSULT', 'MASK'
    UNION ALL SELECT 'tmd', 'INSULT', 'MASK'
    UNION ALL SELECT 'nmd', 'INSULT', 'MASK'
    UNION ALL SELECT '去死吧', 'INSULT', 'MASK'
    UNION ALL SELECT '垃圾东西', 'INSULT', 'MASK'
    UNION ALL SELECT '狗腿子', 'INSULT', 'MASK'
    UNION ALL SELECT '王八', 'INSULT', 'MASK'
    UNION ALL SELECT '畜生', 'INSULT', 'MASK'
    UNION ALL SELECT '贱货', 'INSULT', 'MASK'
    UNION ALL SELECT '骚货', 'INSULT', 'MASK'
    UNION ALL SELECT '滚蛋', 'INSULT', 'MASK'
    UNION ALL SELECT '脑瘫', 'INSULT', 'MASK'
    UNION ALL SELECT '弱智', 'INSULT', 'MASK'
    UNION ALL SELECT '白痴', 'INSULT', 'MASK'
    -- 证件与验证码：只告警。号码本身由 PII 打码负责兜住，
    -- 这里记录的是"用户在问怎么给/该不该给"，给运营看泄露风险
    UNION ALL SELECT '身份证正反面', 'PRIVACY', 'WARN'
    UNION ALL SELECT '身份证照片', 'PRIVACY', 'WARN'
    UNION ALL SELECT '护照号', 'PRIVACY', 'WARN'
    UNION ALL SELECT '社保号', 'PRIVACY', 'WARN'
    UNION ALL SELECT '验证码是多少', 'PRIVACY', 'WARN'
    UNION ALL SELECT '人脸照片', 'PRIVACY', 'WARN'
) w;

UPDATE sensitive_word_template
SET status = 'ARCHIVED'
WHERE code = 'default'
  AND version = 'v1';

UPDATE sensitive_word_template
SET word_count = (SELECT COUNT(*) FROM sensitive_word WHERE tenant_id = 0 AND deleted = 0)
WHERE code = 'default'
  AND version = 'v2';