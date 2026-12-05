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
    effective_from TIMESTAMP   NULL,
    effective_to   TIMESTAMP   NULL,
    submitted_by  VARCHAR(64)  NULL,
    submitted_at  TIMESTAMP    NULL,
    published_by  VARCHAR(64)  NULL,
    published_at  TIMESTAMP    NULL,
    version       INT          NOT NULL DEFAULT 1,
    updated_at    TIMESTAMP    NULL,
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

CREATE TABLE faq_category (
    id        BIGINT AUTO_INCREMENT PRIMARY KEY,
    tenant_id BIGINT      NOT NULL,
    parent_id BIGINT      NULL,
    name      VARCHAR(64) NOT NULL,
    sort_no   INT         NOT NULL DEFAULT 0,
    deleted   TINYINT     NOT NULL DEFAULT 0
);

CREATE TABLE faq_version (
    id         BIGINT AUTO_INCREMENT PRIMARY KEY,
    tenant_id  BIGINT NOT NULL,
    faq_id     BIGINT NOT NULL,
    version    INT    NOT NULL,
    snapshot   CLOB   NOT NULL,
    created_by VARCHAR(64) NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE tenant_phrase (
    id         BIGINT AUTO_INCREMENT PRIMARY KEY,
    tenant_id  BIGINT NOT NULL,
    scene      VARCHAR(32) NOT NULL,
    title      VARCHAR(100) NULL,
    content    VARCHAR(2000) NOT NULL,
    sort_no    INT NOT NULL DEFAULT 0,
    enabled    TINYINT NOT NULL DEFAULT 1,
    remark     VARCHAR(255) NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted    TINYINT NOT NULL DEFAULT 0
);
CREATE INDEX idx_tenant_phrase_scene ON tenant_phrase (tenant_id, scene, enabled, deleted);

CREATE TABLE faq_chitchat (
    id         BIGINT AUTO_INCREMENT PRIMARY KEY,
    tenant_id  BIGINT NOT NULL,
    question   VARCHAR(200) NOT NULL,
    answer     VARCHAR(1000) NOT NULL,
    sort_no    INT NOT NULL DEFAULT 0,
    enabled    TINYINT NOT NULL DEFAULT 1,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted    TINYINT NOT NULL DEFAULT 0
);

CREATE TABLE faq_related (
    id             BIGINT AUTO_INCREMENT PRIMARY KEY,
    tenant_id      BIGINT NOT NULL,
    faq_id         BIGINT NOT NULL,
    related_faq_id BIGINT NOT NULL,
    sort_no        INT NOT NULL DEFAULT 0,
    created_at     TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at     TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted        TINYINT NOT NULL DEFAULT 0
);