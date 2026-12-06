CREATE TABLE qa_call_log (
    id         BIGINT AUTO_INCREMENT PRIMARY KEY,
    tenant_id  BIGINT      NOT NULL,
    app_id     VARCHAR(64) NULL,
    trace_id   VARCHAR(64) NOT NULL,
    question   VARCHAR(500) NULL,
    source     VARCHAR(16) NOT NULL,
    top_score  DECIMAL(6, 5) NOT NULL DEFAULT 0,
    hit_faq_id BIGINT      NULL,
    cost_ms    INT         NOT NULL DEFAULT 0,
    prompt_tokens     INT  NULL,
    completion_tokens INT  NULL,
    created_at TIMESTAMP   NOT NULL
);

CREATE TABLE faq_feedback (
    id         BIGINT AUTO_INCREMENT PRIMARY KEY,
    tenant_id  BIGINT      NOT NULL,
    trace_id   VARCHAR(64) NOT NULL,
    faq_id     BIGINT      NULL,
    useful     TINYINT     NOT NULL,
    remark     VARCHAR(500) NULL,
    created_at TIMESTAMP   NOT NULL
);

CREATE TABLE qa_stat_daily (
    id                BIGINT AUTO_INCREMENT PRIMARY KEY,
    tenant_id         BIGINT NOT NULL,
    stat_date         DATE   NOT NULL,
    total             BIGINT NOT NULL DEFAULT 0,
    faq_hits          BIGINT NOT NULL DEFAULT 0,
    fallbacks         BIGINT NOT NULL DEFAULT 0,
    generated_count   BIGINT NOT NULL DEFAULT 0,
    rejected          BIGINT NOT NULL DEFAULT 0,
    billable_calls    BIGINT NOT NULL DEFAULT 0,
    prompt_tokens     BIGINT NOT NULL DEFAULT 0,
    completion_tokens BIGINT NOT NULL DEFAULT 0,
    cost_ms_sum       BIGINT NOT NULL DEFAULT 0,
    negative_feedback BIGINT NOT NULL DEFAULT 0,
    updated_at        TIMESTAMP NULL,
    CONSTRAINT uk_tenant_date UNIQUE (tenant_id, stat_date)
);

-- 审计检索测试用；字段与 V1 一致，只是去掉 MySQL 专有类型
CREATE TABLE audit_log (
    id         BIGINT AUTO_INCREMENT PRIMARY KEY,
    tenant_id  BIGINT      NULL,
    operator   VARCHAR(64) NULL,
    action     VARCHAR(64) NOT NULL,
    target     VARCHAR(128) NULL,
    detail     TEXT        NULL,
    ip         VARCHAR(64) NULL,
    created_at TIMESTAMP   NOT NULL DEFAULT CURRENT_TIMESTAMP
);

-- Top 榜 join 用，只保留用到的列
CREATE TABLE faq_item (
    id            BIGINT AUTO_INCREMENT PRIMARY KEY,
    tenant_id     BIGINT       NOT NULL,
    category_id   BIGINT       NULL,
    question      VARCHAR(500) NOT NULL,
    question_hash CHAR(64)     NOT NULL,
    answer        TEXT         NOT NULL,
    answer_type   VARCHAR(16)  NOT NULL DEFAULT 'TEXT',
    tags          VARCHAR(500) NULL,
    weight        INT          NOT NULL DEFAULT 0,
    status        VARCHAR(16)  NOT NULL DEFAULT 'DRAFT',
    deleted       TINYINT      NOT NULL DEFAULT 0
);

