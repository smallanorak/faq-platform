CREATE TABLE tenant_webhook (
    id         BIGINT       NOT NULL AUTO_INCREMENT PRIMARY KEY,
    tenant_id  BIGINT       NOT NULL,
    url        VARCHAR(500) NOT NULL,
    secret     VARCHAR(512) NOT NULL,
    events     VARCHAR(255) NOT NULL DEFAULT '*',
    enabled    TINYINT      NOT NULL DEFAULT 1,
    remark     VARCHAR(200) NULL,
    created_at TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP    NULL,
    deleted    TINYINT      NOT NULL DEFAULT 0
);

CREATE TABLE webhook_delivery (
    id            BIGINT      NOT NULL AUTO_INCREMENT PRIMARY KEY,
    tenant_id     BIGINT      NOT NULL,
    webhook_id    BIGINT      NOT NULL,
    event_type    VARCHAR(64) NOT NULL,
    payload       TEXT        NOT NULL,
    status        VARCHAR(16) NOT NULL DEFAULT 'PENDING',
    locked_at     TIMESTAMP   NULL,
    attempts      INT         NOT NULL DEFAULT 0,
    next_retry_at TIMESTAMP   NOT NULL,
    response_code INT         NULL,
    last_error    VARCHAR(500) NULL,
    created_at    TIMESTAMP   NOT NULL DEFAULT CURRENT_TIMESTAMP,
    delivered_at  TIMESTAMP   NULL
);
