-- V16: 多轮会话轮次
--
-- 只存「问 + 答 + 来源」，不存召回明细：历史的作用是让模型知道上一句在说什么，
-- 不是复述上次的检索结果。写入端按租户 + sessionId 追加，读取端取最近 N 轮。
--
-- 与 qa_call_log 的分工：qa_call_log 是统计与审计口径（按事件成行、异步落库），
-- 本表是问答上下文（按轮次成行、与本次回答同步写入），两者不互相替代。
-- 数据量按「会话轮次」增长，建议按 created_at 定期归档：历史轮次的保留价值随时间衰减。

CREATE TABLE qa_session_turn (
    id          BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '轮次ID',
    tenant_id   BIGINT UNSIGNED NOT NULL COMMENT '租户ID',
    session_id  VARCHAR(64)     NOT NULL COMMENT '会话标识，由接入方传入',
    turn_no     INT             NOT NULL DEFAULT 1 COMMENT '会话内轮次序号',
    question    VARCHAR(500)    NOT NULL COMMENT '用户问题（归一化后）',
    answer      TEXT            NOT NULL COMMENT '当轮答案',
    source      VARCHAR(16)     NOT NULL COMMENT '答案来源：FAQ/GENERATED/FALLBACK',
    trace_id    VARCHAR(64)     NULL COMMENT '链路ID',
    created_at  DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    KEY idx_session (tenant_id, session_id, id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT ='问答会话轮次';
