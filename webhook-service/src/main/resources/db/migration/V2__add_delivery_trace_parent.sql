-- Phase 4: W3C trace context (traceparent) of the Kafka consumer that recorded the delivery. The scheduled
-- dispatcher continues that trace for every attempt. NULL for older deliveries or when no span was active.
ALTER TABLE webhook_deliveries ADD COLUMN trace_parent varchar(64);
