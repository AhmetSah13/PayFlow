package com.payflow.payment.outbox;

import java.time.Clock;
import java.util.UUID;

import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.payflow.contracts.EventEnvelope;
import com.payflow.contracts.EventTypes;

import tools.jackson.databind.json.JsonMapper;

/**
 * Writes an event to the outbox. Must run inside the transaction that performs the business change, so the
 * change and the event are committed (or rolled back) together. The event id is assigned here, once.
 */
@Component
public class EventOutbox {

    private final OutboxEventRepository events;
    private final JsonMapper jsonMapper;
    private final Clock clock;
    private final OutboxTracing tracing;

    EventOutbox(OutboxEventRepository events, JsonMapper jsonMapper, Clock clock, OutboxTracing tracing) {
        this.events = events;
        this.jsonMapper = jsonMapper;
        this.clock = clock;
        this.tracing = tracing;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public EventEnvelope<Object> append(String topic, UUID paymentId, String eventType, UUID aggregateId,
            UUID merchantId, UUID correlationId, Object payload) {
        EventEnvelope<Object> envelope = new EventEnvelope<>(UUID.randomUUID(), eventType, EventTypes.SCHEMA_VERSION,
                aggregateId, merchantId, correlationId, clock.instant(), payload);
        events.save(new OutboxEvent(envelope.eventId(), topic, paymentId.toString(), eventType, aggregateId,
                jsonMapper.writeValueAsString(envelope), envelope.occurredAt(), tracing.currentTraceParent()));
        return envelope;
    }
}
