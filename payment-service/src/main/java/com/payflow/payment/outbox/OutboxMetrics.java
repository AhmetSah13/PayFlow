package com.payflow.payment.outbox;

import org.springframework.stereotype.Component;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;

/**
 * Number of outbox events not yet acknowledged by Kafka. Counted in the database (partial index) when metrics are
 * scraped, so it is the real backlog and survives restarts. NaN if the database cannot be queried.
 */
@Component
class OutboxMetrics {

    OutboxMetrics(OutboxEventRepository events, MeterRegistry registry) {
        Gauge.builder("payflow.outbox.pending.events", events, OutboxMetrics::pendingOrNaN)
                .description("Outbox events waiting for a broker acknowledgement")
                .register(registry);
    }

    private static double pendingOrNaN(OutboxEventRepository events) {
        try {
            return events.countByPublishedAtIsNull();
        } catch (RuntimeException e) {
            return Double.NaN;
        }
    }
}
