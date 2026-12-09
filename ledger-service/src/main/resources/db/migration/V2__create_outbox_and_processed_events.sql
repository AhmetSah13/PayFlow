-- Phase 3: transactional outbox and persistent consumer deduplication.

-- Events written in the same local transaction as the business change; published by a scheduled poller.
CREATE TABLE outbox_events (
    id              uuid         PRIMARY KEY,  -- the stable event id (also inside the payload envelope)
    -- Publication order for the single-publisher model.
    sequence_number bigint       GENERATED ALWAYS AS IDENTITY,
    topic           varchar(100) NOT NULL,
    message_key     varchar(100) NOT NULL,
    event_type      varchar(64)  NOT NULL,
    aggregate_id    uuid         NOT NULL,
    payload         text         NOT NULL,
    created_at      timestamptz  NOT NULL,
    published_at    timestamptz,
    CONSTRAINT uk_outbox_events_sequence UNIQUE (sequence_number)
);

CREATE INDEX idx_outbox_events_unpublished ON outbox_events (sequence_number) WHERE published_at IS NULL;
CREATE INDEX idx_outbox_events_aggregate ON outbox_events (aggregate_id);

-- One row per consumed event id; inserted in the same transaction as the resulting state change.
CREATE TABLE processed_events (
    event_id     uuid        PRIMARY KEY,
    event_type   varchar(64) NOT NULL,
    processed_at timestamptz NOT NULL
);
