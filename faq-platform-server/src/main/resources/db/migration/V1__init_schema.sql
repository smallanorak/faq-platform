-- ============================================================
-- FAQ Platform 初始化脚本 V1
-- MySQL 8.0 / utf8mb4
-- 约定：
--   1) 业务表必须带 tenant_id，联合索引以 tenant_id 打头
--   2) 平台级表（tenant / audit_log）不带 tenant_id
--   3) 删除一律软删（deleted），不使用外键
-- ============================================================

CREATE TABLE tenant (
    id               BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '租户ID',
    code             VARCHAR(64)     NOT NULL COMMENT '租户编码，创建后不可修改',
    name             VARCHAR(128)    NOT NULL COMMENT '租户名称',
    isolation        VARCHAR(16)     NOT NULL DEFAULT 'ROW' COMMENT '隔离策略：ROW/SCHEMA/DATABASE',
    status           VARCHAR(16)     NOT NULL DEFAULT 'ENABLED' COMMENT '状态：ENABLED/DISABLED',
    max_faq          INT             NOT NULL DEFAULT 5000 COMMENT 'FAQ 条数配额',
    max_qps          INT             NOT NULL DEFAULT 20 COMMENT 'QPS 配额',
    daily_token_limit BIGINT         NOT NULL DEFAULT 0 COMMENT '每日 token 额度，0 表示不限',
    expire_at        DATETIME(3)     NULL COMMENT '到期时间',
    created_at       DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at       DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    deleted          TINYINT(1)      NOT NULL DEFAULT 0,
    PRIMARY KEY (id),
    UNIQUE KEY uk_tenant_code (code)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT ='租户';

CREATE TABLE tenant_app (
    id          BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '接入应用ID',
    tenant_id   BIGINT UNSIGNED NOT NULL COMMENT '所属租户',
    app_id      VARCHAR(64)     NOT NULL COMMENT '应用标识，全局唯一',
    app_secret  VARCHAR(128)    NOT NULL COMMENT '签名密钥（生产环境加密存储）',
    name        VARCHAR(128)    NULL COMMENT '应用名称',
    status      VARCHAR(16)     NOT NULL DEFAULT 'ENABLED' COMMENT '状态：ENABLED/DISABLED',
    created_at  DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at  DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    deleted     TINYINT(1)      NOT NULL DEFAULT 0,
    PRIMARY KEY (id),
    UNIQUE KEY uk_app_id (app_id),
    KEY idx_tenant (tenant_id, deleted)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT ='接入应用';

CREATE TABLE faq_category (
    id          BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    tenant_id   BIGINT UNSIGNED NOT NULL,
    parent_id   BIGINT UNSIGNED NULL COMMENT '父分类，空表示根节点',
    name        VARCHAR(128)    NOT NULL,
    sort_no     INT             NOT NULL DEFAULT 0,
    created_at  DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at  DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    deleted     TINYINT(1)      NOT NULL DEFAULT 0,
    PRIMARY KEY (id),
    KEY idx_tenant_parent (tenant_id, parent_id, deleted)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT ='FAQ 分类';

-- question_hash 的唯一性由服务层保证：软删后需复用同一问题时，
-- 唯一索引会与 deleted=1 的历史记录冲突，因此这里只建普通索引。
CREATE TABLE faq_item (
    id             BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    tenant_id      BIGINT UNSIGNED NOT NULL,
    category_id    BIGINT UNSIGNED NULL,
    question       VARCHAR(500)    NOT NULL COMMENT '标准问题',
    question_hash  CHAR(64)        NOT NULL COMMENT '归一化问题的 SHA-256',
    answer         MEDIUMTEXT      NOT NULL COMMENT '答案内容',
    answer_type    VARCHAR(16)     NOT NULL DEFAULT 'TEXT' COMMENT 'TEXT/MARKDOWN/LINK',
    tags           VARCHAR(500)    NULL COMMENT '逗号分隔标签',
    weight         INT             NOT NULL DEFAULT 0 COMMENT '权重，参与排序加成',
    status         VARCHAR(16)     NOT NULL DEFAULT 'DRAFT' COMMENT 'DRAFT/PENDING/PUBLISHED/OFFLINE',
    effective_from DATETIME(3)     NULL COMMENT '生效时间',
    effective_to   DATETIME(3)     NULL COMMENT '失效时间',
    version        INT             NOT NULL DEFAULT 1 COMMENT '当前版本号',
    created_by     BIGINT UNSIGNED NULL,
    updated_by     BIGINT UNSIGNED NULL,
    created_at     DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at     DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    deleted        TINYINT(1)      NOT NULL DEFAULT 0,
    PRIMARY KEY (id),
    KEY idx_tenant_status (tenant_id, status, deleted),
    KEY idx_tenant_question (tenant_id, question_hash)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT ='FAQ 标准问题';

CREATE TABLE faq_synonym (
    id          BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    tenant_id   BIGINT UNSIGNED NOT NULL,
    faq_id      BIGINT UNSIGNED NOT NULL,
    synonym     VARCHAR(500)    NOT NULL COMMENT '同义问法',
    sort_no     INT             NOT NULL DEFAULT 0,
    created_at  DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at  DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    deleted     TINYINT(1)      NOT NULL DEFAULT 0,
    PRIMARY KEY (id),
    KEY idx_tenant_faq (tenant_id, faq_id, deleted)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT ='FAQ 同义问法';

CREATE TABLE faq_version (
    id          BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    tenant_id   BIGINT UNSIGNED NOT NULL,
    faq_id      BIGINT UNSIGNED NOT NULL,
    version     INT             NOT NULL,
    snapshot    JSON            NOT NULL COMMENT '发布快照，支持回滚与 diff',
    created_by  BIGINT UNSIGNED NULL,
    created_at  DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_faq_version (tenant_id, faq_id, version)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT ='FAQ 版本快照';

CREATE TABLE qa_call_log (
    id          BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    tenant_id   BIGINT UNSIGNED NOT NULL,
    app_id      VARCHAR(64)     NULL COMMENT '接入应用标识（业务 appId）',
    trace_id    VARCHAR(64)     NOT NULL,
    question    VARCHAR(500)    NULL,
    source      VARCHAR(16)     NOT NULL COMMENT 'FAQ/GENERATED/FALLBACK/REJECTED',
    top_score   DECIMAL(6, 5)   NOT NULL DEFAULT 0,
    hit_faq_id  BIGINT UNSIGNED NULL,
    cost_ms     INT             NOT NULL DEFAULT 0,
    created_at  DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    KEY idx_tenant_time (tenant_id, created_at),
    KEY idx_trace (trace_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT ='问答调用日志';

CREATE TABLE faq_feedback (
    id          BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    tenant_id   BIGINT UNSIGNED NOT NULL,
    trace_id    VARCHAR(64)     NOT NULL,
    useful      TINYINT(1)      NOT NULL COMMENT '1 有用 / 0 没用',
    remark      VARCHAR(500)    NULL,
    created_at  DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    KEY idx_tenant_time (tenant_id, created_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT ='问答反馈';

CREATE TABLE audit_log (
    id          BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    tenant_id   BIGINT UNSIGNED NULL COMMENT '平台级操作可为空',
    operator    VARCHAR(64)     NULL,
    action      VARCHAR(64)     NOT NULL COMMENT '如 TENANT_CREATE / FAQ_PUBLISH',
    target      VARCHAR(128)    NULL,
    detail      TEXT            NULL,
    ip          VARCHAR(64)     NULL,
    created_at  DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    KEY idx_tenant_time (tenant_id, created_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT ='操作审计';
