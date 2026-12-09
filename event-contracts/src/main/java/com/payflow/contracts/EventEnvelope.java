package com.payflow.contracts;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * Common metadata of every PayFlow event.
 *
 * @param eventId       stable identifier, assigned once when the event is written to the outbox
 * @param eventType     one of {@link EventTypes}
 * @param schemaVersion version of the payload schema for this event type
 * @param aggregateId   payment id for payment/ledger events, refund id for refund events
 * @param merchantId    owning merchant (taken from the server-side record, never from client input)
 * @param correlationId identifier of the business operation (payment or refund) the event belongs to
 * @param occurredAt    UTC time the event was recorded
 * @param payload       event-specific data
 */
public record EventEnvelope<P>(UUID eventId, String eventType, int schemaVersion, UUID aggregateId,
        UUID merchantId, UUID correlationId, Instant occurredAt, P payload) {

    public EventEnvelope {
        Objects.requireNonNull(eventId, "eventId");
        Objects.requireNonNull(eventType, "eventType");
        Objects.requireNonNull(aggregateId, "aggregateId");
        Objects.requireNonNull(merchantId, "merchantId");
        Objects.requireNonNull(correlationId, "correlationId");
        Objects.requireNonNull(occurredAt, "occurredAt");
        Objects.requireNonNull(payload, "payload");
    }
}
