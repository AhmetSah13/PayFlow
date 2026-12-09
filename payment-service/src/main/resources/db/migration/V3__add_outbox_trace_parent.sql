-- Phase 4: W3C trace context (traceparent) of the transaction that wrote the event. The scheduled publisher runs
-- outside that transaction's request or consumer context and continues the stored trace when it sends the event.
-- NULL for events written before Phase 4 or while no span was active; such events are published without it.
ALTER TABLE outbox_events ADD COLUMN trace_parent varchar(64);
