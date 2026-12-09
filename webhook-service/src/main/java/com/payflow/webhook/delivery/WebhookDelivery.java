package com.payflow.webhook.delivery;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

/** Delivery of one event to one destination. Transitions: PENDING -> SUCCEEDED | FAILED (after max attempts). */
@Entity
@Table(name = "webhook_deliveries")
public class WebhookDelivery {

    private static final int MAX_ERROR_LENGTH = 255;

    @Id
    private UUID id;

    @Column(name = "event_id", nullable = false, updatable = false)
    private UUID eventId;

    @Column(name = "event_type", nullable = false, length = 64, updatable = false)
    private String eventType;

    @Column(name = "merchant_id", nullable = false, updatable = false)
    private UUID merchantId;

    @Column(nullable = false, length = 64, updatable = false)
    private String destination;

    @Column(nullable = false, updatable = false)
    private String payload;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private DeliveryStatus status;

    @Column(name = "attempt_count", nullable = false)
    private int attemptCount;

    @Column(name = "next_attempt_at")
    private Instant nextAttemptAt;

    @Column(name = "last_attempt_at")
    private Instant lastAttemptAt;

    @Column(name = "last_response_status")
    private Integer lastResponseStatus;

    @Column(name = "last_error", length = MAX_ERROR_LENGTH)
    private String lastError;

    @Column(name = "delivered_at")
    private Instant deliveredAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Version
    private Long version;

    /** W3C traceparent of the consumer that recorded the delivery; null if no span was active. */
    @Column(name = "trace_parent", length = 64, updatable = false)
    private String traceParent;

    protected WebhookDelivery() {
    }

    void recordSuccess(int responseStatus, Instant now) {
        requirePending();
        attemptCount++;
        status = DeliveryStatus.SUCCEEDED;
        lastResponseStatus = responseStatus;
        lastError = null;
        lastAttemptAt = now;
        deliveredAt = now;
        nextAttemptAt = null;
        updatedAt = now;
    }

    /** Schedules a retry, or gives up after {@code maxAttempts}. */
    void recordFailure(Integer responseStatus, String error, Instant now, int maxAttempts, Duration retryDelay) {
        requirePending();
        attemptCount++;
        lastResponseStatus = responseStatus;
        lastError = error != null && error.length() > MAX_ERROR_LENGTH ? error.substring(0, MAX_ERROR_LENGTH) : error;
        lastAttemptAt = now;
        updatedAt = now;
        if (attemptCount >= maxAttempts) {
            status = DeliveryStatus.FAILED;
            nextAttemptAt = null;
        } else {
            nextAttemptAt = now.plus(retryDelay);
        }
    }

    private void requirePending() {
        if (status != DeliveryStatus.PENDING) {
            throw new IllegalStateException("Delivery " + id + " is " + status);
        }
    }

    public UUID getId() {
        return id;
    }

    public UUID getEventId() {
        return eventId;
    }

    public String getEventType() {
        return eventType;
    }

    public UUID getMerchantId() {
        return merchantId;
    }

    public String getDestination() {
        return destination;
    }

    public String getPayload() {
        return payload;
    }

    public DeliveryStatus getStatus() {
        return status;
    }

    public int getAttemptCount() {
        return attemptCount;
    }

    public Instant getNextAttemptAt() {
        return nextAttemptAt;
    }

    public Instant getLastAttemptAt() {
        return lastAttemptAt;
    }

    public Integer getLastResponseStatus() {
        return lastResponseStatus;
    }

    public String getLastError() {
        return lastError;
    }

    public Instant getDeliveredAt() {
        return deliveredAt;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    public String getTraceParent() {
        return traceParent;
    }
}
