CREATE TABLE merchants (
    id               uuid         PRIMARY KEY,
    name             varchar(100) NOT NULL,
    keycloak_subject varchar(64)  NOT NULL,
    status           varchar(16)  NOT NULL,
    created_at       timestamptz  NOT NULL,
    updated_at       timestamptz  NOT NULL,
    version          bigint       NOT NULL,
    -- One merchant per identity: the token subject is the ownership key.
    CONSTRAINT uk_merchants_keycloak_subject UNIQUE (keycloak_subject),
    CONSTRAINT ck_merchants_status CHECK (status IN ('ACTIVE', 'SUSPENDED'))
);

CREATE INDEX idx_merchants_created_at ON merchants (created_at DESC);
