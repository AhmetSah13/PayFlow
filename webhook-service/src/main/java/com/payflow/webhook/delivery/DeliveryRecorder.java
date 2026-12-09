package com.payflow.webhook.delivery;

import java.time.Clock;
import java.time.Instant;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.payflow.contracts.EventEnvelope;
import com.payflow.contracts.payment.PaymentFailed;
import com.payflow.contracts.payment.PaymentSucceeded;
import com.payflow.contracts.payment.RefundFailed;
import com.payflow.contracts.payment.RefundSucceeded;
import com.payflow.webhook.messaging.InvalidEventException;

import tools.jackson.databind.json.JsonMapper;

/**
 * Turns a final event into a persistent PENDING delivery. The unique (event id, destination) constraint makes
 * repeated or concurrent deliveries of the same Kafka message create exactly one delivery record.
 */
@Service
public class DeliveryRecorder {

    private static final Logger log = LoggerFactory.getLogger(DeliveryRecorder.class);

    private final WebhookDeliveryRepository deliveries;
    private final WebhookProperties properties;
    private final JsonMapper jsonMapper;
    private final Clock clock;
    private final DeliveryTracing tracing;

    DeliveryRecorder(WebhookDeliveryRepository deliveries, WebhookProperties properties, JsonMapper jsonMapper,
            Clock clock, DeliveryTracing tracing) {
        this.deliveries = deliveries;
        this.properties = properties;
        this.jsonMapper = jsonMapper;
        this.clock = clock;
        this.tracing = tracing;
    }

    /**
     * Body sent to the receiver. {@code id} is the stable event id (also sent as the {@code PayFlow-Event-Id}
     * header) and is the first field, so receivers can deduplicate on it.
     */
    record WebhookBody(UUID id, String type, int schemaVersion, Instant occurredAt, UUID merchantId, Object data) {
    }

    @Transactional
    public void record(String messageKey, EventEnvelope<?> event) {
        UUID paymentId = switch (event.payload()) {
            case PaymentSucceeded succeeded -> succeeded.paymentId();
            case PaymentFailed failed -> failed.paymentId();
            case RefundSucceeded succeeded -> succeeded.paymentId();
            case RefundFailed failed -> failed.paymentId();
            default -> throw new InvalidEventException("Not a final event: " + event.eventType());
        };
        if (!paymentId.toString().equals(messageKey)) {
            throw new InvalidEventException("Message key " + messageKey + " does not match payment " + paymentId);
        }
        String body = jsonMapper.writeValueAsString(new WebhookBody(event.eventId(), event.eventType(),
                event.schemaVersion(), event.occurredAt(), event.merchantId(), event.payload()));
        int created = deliveries.insertIfAbsent(UUID.randomUUID(), event.eventId(), event.eventType(),
                event.merchantId(), properties.destinationName(), body, clock.instant(), tracing.currentTraceParent());
        if (created == 0) {
            log.info("Delivery for event {} already exists; duplicate ignored", event.eventId());
        }
    }
}
