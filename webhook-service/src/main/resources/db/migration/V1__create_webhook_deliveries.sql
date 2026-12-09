-- One delivery per (event, destination). The unique constraint is also the consumer deduplication marker:
-- a repeated Kafka message can never create a second delivery.
CREATE TABLE webhook_deliveries (
    id                   uuid         PRIMARY KEY,
    event_id             uuid         NOT NULL,
    event_type           varchar(64)  NOT NULL,
    merchant_id          uuid         NOT NULL,
    destination          varchar(64)  NOT NULL,
    -- Exact JSON body that is signed and sent; stored once so every retry sends identical bytes.
    payload              text         NOT NULL,
    status               varchar(16)  NOT NULL,
    attempt_count        integer      NOT NULL,
    next_attempt_at      timestamptz,
    last_attempt_at      timestamptz,
    last_response_status integer,
    last_error           varchar(255),
    delivered_at         timestamptz,
    created_at           timestamptz  NOT NULL,
    updated_at           timestamptz  NOT NULL,
    version              bigint       NOT NULL,
    CONSTRAINT uk_webhook_deliveries_event_destination UNIQUE (event_id, destination),
    CONSTRAINT ck_webhook_deliveries_status CHECK (status IN ('PENDING', 'SUCCEEDED', 'FAILED')),
    CONSTRAINT ck_webhook_deliveries_attempts CHECK (attempt_count >= 0),
    CONSTRAINT ck_webhook_deliveries_schedule CHECK ((status = 'PENDING') = (next_attempt_at IS NOT NULL))
);

CREATE INDEX idx_webhook_deliveries_due ON webhook_deliveries (next_attempt_at) WHERE status = 'PENDING';
CREATE INDEX idx_webhook_deliveries_merchant_created ON webhook_deliveries (merchant_id, created_at DESC);
