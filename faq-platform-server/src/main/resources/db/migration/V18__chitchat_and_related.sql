-- V18: 闲聊问答库 + FAQ 关联问题。
--
-- 闲聊：独立于专业问答的低优先级问答对，用于寒暄（你好 / 谢谢 / 在吗）。
-- 只按租户启用状态参与 Pipeline 兜底前的一次轻量匹配，不占用召回索引。
--
-- 关联问题：FAQ 命中后可推荐的相关问题。不参与召回，只做「命中后附带推荐」，
-- 由管理接口维护关联关系，前端/接入方按命中 FAQ 查询。

CREATE TABLE faq_chitchat (
    id          BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    tenant_id   BIGINT UNSIGNED NOT NULL,
    question    VARCHAR(200)    NOT NULL COMMENT '闲聊问句',
    answer      VARCHAR(1000)   NOT NULL COMMENT '闲聊回复',
    sort_no     INT             NOT NULL DEFAULT 0,
    enabled     TINYINT(1)      NOT NULL DEFAULT 1,
    created_at  DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at  DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    deleted     TINYINT(1)      NOT NULL DEFAULT 0,
    PRIMARY KEY (id),
    KEY idx_tenant_enabled (tenant_id, enabled, deleted)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT ='闲聊问答';

CREATE TABLE faq_related (
    id              BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    tenant_id       BIGINT UNSIGNED NOT NULL,
    faq_id          BIGINT UNSIGNED NOT NULL,
    related_faq_id  BIGINT UNSIGNED NOT NULL COMMENT '关联的 FAQ',
    sort_no         INT             NOT NULL DEFAULT 0,
    created_at      DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at      DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    deleted         TINYINT(1)      NOT NULL DEFAULT 0,
    PRIMARY KEY (id),
    KEY idx_tenant_faq (tenant_id, faq_id, deleted),
    KEY idx_tenant_related (tenant_id, related_faq_id, deleted)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT ='FAQ 关联问题';
