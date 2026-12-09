package com.payflow.webhook.delivery;

import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;

/**
 * Process-local counter of webhook delivery attempts by outcome, incremented after the attempt's transaction
 * commits: {@code delivered}, {@code retry_scheduled} (failed attempt, will be retried) or {@code failed}
 * (attempts exhausted). Resets on restart; the delivery records remain the source of truth.
 */
@Component
class DeliveryMetrics {

    private static final String NAME = "payflow.webhook.attempts";

    private final Counter delivered;
    private final Counter retryScheduled;
    private final Counter failed;

    DeliveryMetrics(MeterRegistry registry) {
        delivered = counter(registry, "delivered");
        retryScheduled = counter(registry, "retry_scheduled");
        failed = counter(registry, "failed");
    }

    void recordAttempt(DeliveryStatus statusAfterAttempt) {
        Counter counter = switch (statusAfterAttempt) {
            case SUCCEEDED -> delivered;
            case PENDING -> retryScheduled;
            case FAILED -> failed;
        };
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            counter.increment();
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                counter.increment();
            }
        });
    }

    private static Counter counter(MeterRegistry registry, String outcome) {
        return Counter.builder(NAME)
                .description("Webhook delivery attempts by outcome (process-local, since service start)")
                .tag("outcome", outcome)
                .register(registry);
    }
}
