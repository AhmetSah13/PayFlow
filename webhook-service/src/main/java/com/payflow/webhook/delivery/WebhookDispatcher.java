package com.payflow.webhook.delivery;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Polls due deliveries from the database, so pending deliveries survive restarts. Each attempt runs in its own
 * transaction holding the delivery's row lock. Retries use exponential back-off up to {@code max-attempts};
 * a delivery that exhausts them becomes FAILED and is not retried automatically. A single dispatcher instance is
 * assumed; the row lock only prevents a second instance from sending the same delivery concurrently.
 */
@Component
public class WebhookDispatcher {

    private static final Logger log = LoggerFactory.getLogger(WebhookDispatcher.class);

    private final WebhookDeliveryRepository deliveries;
    private final WebhookSender sender;
    private final WebhookProperties properties;
    private final TransactionTemplate transaction;
    private final Clock clock;
    private final DeliveryTracing tracing;
    private final DeliveryMetrics metrics;

    WebhookDispatcher(WebhookDeliveryRepository deliveries, WebhookSender sender, WebhookProperties properties,
            TransactionTemplate transaction, Clock clock, DeliveryTracing tracing, DeliveryMetrics metrics) {
        this.deliveries = deliveries;
        this.sender = sender;
        this.properties = properties;
        this.transaction = transaction;
        this.clock = clock;
        this.tracing = tracing;
        this.metrics = metrics;
    }

    @Scheduled(fixedDelayString = "${payflow.webhook.dispatch-interval-ms:1000}")
    void dispatchScheduled() {
        try {
            dispatchDue();
        } catch (RuntimeException e) {
            log.warn("Webhook dispatch run failed: {}", e.toString());
        }
    }

    /** Attempts every delivery that is due now; returns the number of attempts made. */
    public int dispatchDue() {
        List<UUID> due = deliveries.findDueIds(clock.instant(), properties.batchSize());
        int attempts = 0;
        for (UUID id : due) {
            Boolean attempted = transaction.execute(status -> deliveries.lockDue(id, clock.instant())
                    .map(delivery -> {
                        tracing.attemptInSpan(delivery, () -> attempt(delivery));
                        metrics.recordAttempt(delivery.getStatus());
                        return true;
                    })
                    .orElse(false));
            if (Boolean.TRUE.equals(attempted)) {
                attempts++;
            }
        }
        return attempts;
    }

    private void attempt(WebhookDelivery delivery) {
        WebhookSender.Result result = sender.send(delivery);
        Instant now = clock.instant();
        if (result.success()) {
            delivery.recordSuccess(result.responseStatus(), now);
            log.info("Webhook {} for event {} delivered (HTTP {})", delivery.getId(), delivery.getEventId(),
                    result.responseStatus());
            return;
        }
        delivery.recordFailure(result.responseStatus(), result.error(), now, properties.maxAttempts(),
                retryDelay(delivery.getAttemptCount() + 1));
        if (delivery.getStatus() == DeliveryStatus.FAILED) {
            log.warn("Webhook {} for event {} failed permanently after {} attempts: {}", delivery.getId(),
                    delivery.getEventId(), delivery.getAttemptCount(), result.error());
        } else {
            log.info("Webhook {} attempt {} failed ({}); retry at {}", delivery.getId(), delivery.getAttemptCount(),
                    result.error(), delivery.getNextAttemptAt());
        }
    }

    /** Exponential: initial x 2^(attempt-1), capped at max-backoff. */
    Duration retryDelay(int attemptNumber) {
        Duration delay = properties.initialBackoff();
        for (int i = 1; i < attemptNumber && delay.compareTo(properties.maxBackoff()) < 0; i++) {
            delay = delay.multipliedBy(2);
        }
        return delay.compareTo(properties.maxBackoff()) > 0 ? properties.maxBackoff() : delay;
    }
}
