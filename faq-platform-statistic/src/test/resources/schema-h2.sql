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
    cost_ms_sum       BIGINT NOT NULL DEFAULT 0,
    negative_feedback BIGINT NOT NULL DEFAULT 0,
    updated_at        TIMESTAMP NULL,
    CONSTRAINT uk_tenant_date UNIQUE (tenant_id, stat_date)
);
