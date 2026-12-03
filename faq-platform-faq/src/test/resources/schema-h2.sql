CREATE TABLE faq_item (
    id            BIGINT AUTO_INCREMENT PRIMARY KEY,
    tenant_id     BIGINT       NOT NULL,
    category_id   BIGINT       NULL,
    question      VARCHAR(500) NOT NULL,
    question_hash VARCHAR(128) NOT NULL,
    answer        CLOB         NOT NULL,
    answer_type   VARCHAR(16)  NOT NULL DEFAULT 'TEXT',
    tags          VARCHAR(500) NULL,
    weight        INT          NOT NULL DEFAULT 0,
    status        VARCHAR(16)  NOT NULL DEFAULT 'DRAFT',
    deleted       TINYINT      NOT NULL DEFAULT 0,
    CONSTRAINT uk_tenant_question_hash UNIQUE (tenant_id, question_hash)
);

CREATE TABLE faq_synonym (
    id        BIGINT AUTO_INCREMENT PRIMARY KEY,
    tenant_id BIGINT       NOT NULL,
    faq_id    BIGINT       NOT NULL,
    synonym   VARCHAR(500) NOT NULL,
    sort_no   INT          NOT NULL DEFAULT 0,
    deleted   TINYINT      NOT NULL DEFAULT 0
);
