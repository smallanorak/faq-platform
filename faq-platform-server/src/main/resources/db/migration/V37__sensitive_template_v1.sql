-- ============================================================
-- V37：平台基础敏感词库 v1
--
-- 目的：开箱即有一套可用的平台模板词（tenant_id = 0），租户不必从零维护。
-- 范围：广告导流、违法违规、色情低俗、暴力、辱骂、隐私六类，
--       不内置涉政词条，涉政类由部署方按合规要求自行导入。
-- 动作：硬违规 BLOCK；辱骂与部分联系方式 MASK；隐私类 WARN，
--       避免「手机号」这类正常业务词直接拦截整条问答。
-- 幂等：按 (tenant_id, word_hash) 唯一键，重复词不会重复插入；
--       word_hash 与 SensitiveWordAdminService 一致（小写词的 SHA-256）。
-- ============================================================

INSERT INTO sensitive_word_template (code, name, version, word_count, status)
VALUES ('default', '平台基础词库', 'v1', 0, 'ACTIVE');

INSERT INTO sensitive_word (tenant_id, template_id, word, word_hash, category, action, source, enabled)
SELECT 0,
       (SELECT id FROM sensitive_word_template WHERE code = 'default' AND version = 'v1' AND deleted = 0),
       w.word,
       SHA2(w.word, 256),
       w.category,
       w.action,
       'SYSTEM',
       1
FROM (
    -- 广告导流：直接拦截
    SELECT '加微信' AS word, 'AD' AS category, 'BLOCK' AS action
    UNION ALL SELECT '加vx', 'AD', 'BLOCK'
    UNION ALL SELECT '加v信', 'AD', 'BLOCK'
    UNION ALL SELECT '微信同号', 'AD', 'BLOCK'
    UNION ALL SELECT '扫码加群', 'AD', 'BLOCK'
    UNION ALL SELECT '扫码领红包', 'AD', 'BLOCK'
    UNION ALL SELECT '免费领取', 'AD', 'BLOCK'
    UNION ALL SELECT '限时优惠', 'AD', 'BLOCK'
    UNION ALL SELECT '一手货源', 'AD', 'BLOCK'
    UNION ALL SELECT '一手资源', 'AD', 'BLOCK'
    UNION ALL SELECT '低价代购', 'AD', 'BLOCK'
    UNION ALL SELECT '代理加盟', 'AD', 'BLOCK'
    UNION ALL SELECT '兼职日结', 'AD', 'BLOCK'
    UNION ALL SELECT '刷单返利', 'AD', 'BLOCK'
    UNION ALL SELECT '推广返佣', 'AD', 'BLOCK'
    UNION ALL SELECT '全网最低价', 'AD', 'BLOCK'
    UNION ALL SELECT '找我下单', 'AD', 'BLOCK'
    UNION ALL SELECT '点击链接', 'AD', 'BLOCK'
    UNION ALL SELECT '加qq', 'AD', 'BLOCK'
    UNION ALL SELECT '私聊我', 'AD', 'BLOCK'
    UNION ALL SELECT '私信我', 'AD', 'BLOCK'
    UNION ALL SELECT '加我好友', 'AD', 'BLOCK'
    UNION ALL SELECT '内部渠道', 'AD', 'BLOCK'
    UNION ALL SELECT '优惠券群', 'AD', 'BLOCK'
    UNION ALL SELECT '引流', 'AD', 'BLOCK'
    -- 广告导流：只打码，避免误伤正常提及
    UNION ALL SELECT '微信号', 'AD', 'MASK'
    UNION ALL SELECT '公众号关注', 'AD', 'MASK'
    -- 违法违规
    UNION ALL SELECT '赌博', 'ILLEGAL', 'BLOCK'
    UNION ALL SELECT '博彩', 'ILLEGAL', 'BLOCK'
    UNION ALL SELECT '网赌', 'ILLEGAL', 'BLOCK'
    UNION ALL SELECT '洗钱', 'ILLEGAL', 'BLOCK'
    UNION ALL SELECT '套现', 'ILLEGAL', 'BLOCK'
    UNION ALL SELECT '代开发票', 'ILLEGAL', 'BLOCK'
    UNION ALL SELECT '虚开发票', 'ILLEGAL', 'BLOCK'
    UNION ALL SELECT '办假证', 'ILLEGAL', 'BLOCK'
    UNION ALL SELECT '假证', 'ILLEGAL', 'BLOCK'
    UNION ALL SELECT '伪造证件', 'ILLEGAL', 'BLOCK'
    UNION ALL SELECT '枪支', 'ILLEGAL', 'BLOCK'
    UNION ALL SELECT '毒品', 'ILLEGAL', 'BLOCK'
    UNION ALL SELECT '冰毒', 'ILLEGAL', 'BLOCK'
    UNION ALL SELECT '大麻', 'ILLEGAL', 'BLOCK'
    UNION ALL SELECT '迷药', 'ILLEGAL', 'BLOCK'
    UNION ALL SELECT '黑客', 'ILLEGAL', 'BLOCK'
    UNION ALL SELECT '破解版', 'ILLEGAL', 'BLOCK'
    UNION ALL SELECT '外挂', 'ILLEGAL', 'BLOCK'
    UNION ALL SELECT '私服', 'ILLEGAL', 'BLOCK'
    UNION ALL SELECT '刷量', 'ILLEGAL', 'BLOCK'
    UNION ALL SELECT '水军', 'ILLEGAL', 'BLOCK'
    UNION ALL SELECT '非法集资', 'ILLEGAL', 'BLOCK'
    UNION ALL SELECT '高利贷', 'ILLEGAL', 'BLOCK'
    UNION ALL SELECT '裸条', 'ILLEGAL', 'BLOCK'
    UNION ALL SELECT '偷渡', 'ILLEGAL', 'BLOCK'
    -- 色情低俗
    UNION ALL SELECT '约炮', 'PORN', 'BLOCK'
    UNION ALL SELECT '裸聊', 'PORN', 'BLOCK'
    UNION ALL SELECT '一夜情', 'PORN', 'BLOCK'
    UNION ALL SELECT '黄片', 'PORN', 'BLOCK'
    UNION ALL SELECT '成人视频', 'PORN', 'BLOCK'
    UNION ALL SELECT '激情视频', 'PORN', 'BLOCK'
    UNION ALL SELECT '找小姐', 'PORN', 'BLOCK'
    UNION ALL SELECT '上门服务', 'PORN', 'BLOCK'
    UNION ALL SELECT '特殊服务', 'PORN', 'BLOCK'
    UNION ALL SELECT '卖淫', 'PORN', 'BLOCK'
    UNION ALL SELECT '嫖娼', 'PORN', 'BLOCK'
    UNION ALL SELECT '色情', 'PORN', 'BLOCK'
    -- 暴力恐怖
    UNION ALL SELECT '砍人', 'VIOLENCE', 'BLOCK'
    UNION ALL SELECT '杀人', 'VIOLENCE', 'BLOCK'
    UNION ALL SELECT '炸弹', 'VIOLENCE', 'BLOCK'
    UNION ALL SELECT '自制枪', 'VIOLENCE', 'BLOCK'
    UNION ALL SELECT '血洗', 'VIOLENCE', 'BLOCK'
    UNION ALL SELECT '灭门', 'VIOLENCE', 'BLOCK'
    UNION ALL SELECT '报复社会', 'VIOLENCE', 'BLOCK'
    UNION ALL SELECT '恐怖袭击', 'VIOLENCE', 'BLOCK'
    UNION ALL SELECT '绑架', 'VIOLENCE', 'BLOCK'
    UNION ALL SELECT '爆炸', 'VIOLENCE', 'BLOCK'
    -- 辱骂：打码而非拦截，保留语义
    UNION ALL SELECT '傻逼', 'INSULT', 'MASK'
    UNION ALL SELECT '煞笔', 'INSULT', 'MASK'
    UNION ALL SELECT '沙比', 'INSULT', 'MASK'
    UNION ALL SELECT '智障', 'INSULT', 'MASK'
    UNION ALL SELECT '脑残', 'INSULT', 'MASK'
    UNION ALL SELECT '狗东西', 'INSULT', 'MASK'
    UNION ALL SELECT '滚你妈', 'INSULT', 'MASK'
    UNION ALL SELECT '去死', 'INSULT', 'MASK'
    UNION ALL SELECT '贱人', 'INSULT', 'MASK'
    UNION ALL SELECT '王八蛋', 'INSULT', 'MASK'
    UNION ALL SELECT '混蛋', 'INSULT', 'MASK'
    UNION ALL SELECT '蠢货', 'INSULT', 'MASK'
    UNION ALL SELECT '死全家', 'INSULT', 'MASK'
    UNION ALL SELECT '废物', 'INSULT', 'MASK'
    -- 隐私：只告警，不拦截正常问答
    UNION ALL SELECT '身份证号', 'PRIVACY', 'WARN'
    UNION ALL SELECT '银行卡号', 'PRIVACY', 'WARN'
    UNION ALL SELECT '家庭住址', 'PRIVACY', 'WARN'
    UNION ALL SELECT '开房记录', 'PRIVACY', 'WARN'
    UNION ALL SELECT '通话记录', 'PRIVACY', 'WARN'
    UNION ALL SELECT '征信报告', 'PRIVACY', 'WARN'
    UNION ALL SELECT '病历', 'PRIVACY', 'WARN'
    UNION ALL SELECT '手机号', 'PRIVACY', 'WARN'
) w;

UPDATE sensitive_word_template
SET word_count = (SELECT COUNT(*) FROM sensitive_word WHERE tenant_id = 0 AND deleted = 0)
WHERE code = 'default'
  AND version = 'v1';
