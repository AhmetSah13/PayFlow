-- Monetary amounts: NUMERIC(19,2), strictly positive, TRY only. Timestamps: timestamptz (UTC).

CREATE TABLE payments (
    id             uuid          PRIMARY KEY,
    merchant_id    uuid          NOT NULL,
    amount         numeric(19,2) NOT NULL,
    currency       varchar(3)    NOT NULL,
    payment_method varchar(32)   NOT NULL,
    description    varchar(255),
    status         varchar(16)   NOT NULL,
    failure_reason varchar(64),
    created_at     timestamptz   NOT NULL,
    updated_at     timestamptz   NOT NULL,
    version        bigint        NOT NULL,
    CONSTRAINT ck_payments_amount CHECK (amount > 0),
    CONSTRAINT ck_payments_currency CHECK (currency = 'TRY'),
    CONSTRAINT ck_payments_status CHECK (status IN ('PENDING', 'SUCCEEDED', 'FAILED'))
);

CREATE INDEX idx_payments_merchant_created ON payments (merchant_id, created_at DESC);

-- State of the internal simulated payment provider. Kept so a later saga can void an authorization.
CREATE TABLE simulated_authorizations (
    id          uuid          PRIMARY KEY,
    payment_id  uuid          NOT NULL REFERENCES payments (id),
    amount      numeric(19,2) NOT NULL,
    currency    varchar(3)    NOT NULL,
    status      varchar(16)   NOT NULL,
    decline_code varchar(64),
    created_at  timestamptz   NOT NULL,
    updated_at  timestamptz   NOT NULL,
    version     bigint        NOT NULL,
    -- At most one authorization attempt per payment.
    CONSTRAINT uk_simulated_authorizations_payment UNIQUE (payment_id),
    CONSTRAINT ck_simulated_authorizations_status CHECK (status IN ('AUTHORIZED', 'DECLINED', 'VOIDED'))
);

CREATE TABLE refunds (
    id             uuid          PRIMARY KEY,
    payment_id     uuid          NOT NULL REFERENCES payments (id),
    merchant_id    uuid          NOT NULL,
    amount         numeric(19,2) NOT NULL,
    currency       varchar(3)    NOT NULL,
    status         varchar(16)   NOT NULL,
    failure_reason varchar(64),
    created_at     timestamptz   NOT NULL,
    updated_at     timestamptz   NOT NULL,
    version        bigint        NOT NULL,
    CONSTRAINT ck_refunds_amount CHECK (amount > 0),
    CONSTRAINT ck_refunds_currency CHECK (currency = 'TRY'),
    CONSTRAINT ck_refunds_status CHECK (status IN ('PENDING', 'SUCCEEDED', 'FAILED'))
);

-- A payment can have at most one in-flight or successful full refund. A FAILED refund may be retried.
CREATE UNIQUE INDEX uk_refunds_one_active_per_payment ON refunds (payment_id)
    WHERE status IN ('PENDING', 'SUCCEEDED');
CREATE INDEX idx_refunds_merchant_created ON refunds (merchant_id, created_at DESC);

CREATE TABLE idempotency_records (
    id                  uuid         PRIMARY KEY,
    merchant_id         uuid         NOT NULL,
    operation           varchar(32)  NOT NULL,
    idempotency_key     varchar(100) NOT NULL,
    request_fingerprint varchar(64)  NOT NULL,
    resource_id         uuid         NOT NULL,
    created_at          timestamptz  NOT NULL,
    -- Keys are scoped to merchant and operation; this constraint serializes concurrent duplicates.
    CONSTRAINT uk_idempotency_scope UNIQUE (merchant_id, operation, idempotency_key),
    CONSTRAINT ck_idempotency_operation CHECK (operation IN ('CREATE_PAYMENT', 'CREATE_REFUND'))
);
