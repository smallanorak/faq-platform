-- V17: 生成计量与租户级系统提示词
--
-- 计量：只记 token，不记金额。单价随模型与供应商变化，放在外面算比落到表里更稳。
-- 非生成请求（FAQ 直出、兜底、拦截）两列为 NULL，和「用量为 0」区分开。
--
-- 提示词：租户口径不同（称呼、业务边界、话术要求），放在 tenant 上按租户覆盖，
-- 空串表示用插件默认值。改了之后本机立即生效，多实例最多滞后一个缓存周期。

ALTER TABLE tenant
    ADD COLUMN llm_system_prompt VARCHAR(1000) NULL COMMENT '租户级系统提示词，空表示用插件默认值';

ALTER TABLE qa_call_log
    ADD COLUMN prompt_tokens INT NULL COMMENT '提示词 token 数，非生成请求为空',
    ADD COLUMN completion_tokens INT NULL COMMENT '生成 token 数，非生成请求为空';
