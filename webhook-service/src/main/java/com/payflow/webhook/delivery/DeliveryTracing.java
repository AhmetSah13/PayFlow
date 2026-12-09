package com.payflow.webhook.delivery;

import java.util.HashMap;
import java.util.Map;

import org.springframework.stereotype.Component;

import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import io.micrometer.tracing.propagation.Propagator;

/**
 * Carries the trace context from the Kafka consumer that records a delivery to the scheduled dispatcher that sends
 * it later. The W3C {@code traceparent} is stored with the delivery and every attempt runs in a "webhook delivery"
 * span of that trace. The outgoing request itself carries no trace headers (the demo receiver is not traced).
 */
@Component
class DeliveryTracing {

    private static final String TRACEPARENT = "traceparent";

    private final Tracer tracer;
    private final Propagator propagator;

    DeliveryTracing(Tracer tracer, Propagator propagator) {
        this.tracer = tracer;
        this.propagator = propagator;
    }

    /** The current W3C traceparent, or {@code null} when no span is active. */
    String currentTraceParent() {
        Span span = tracer.currentSpan();
        if (span == null || span.isNoop()) {
            return null;
        }
        Map<String, String> carrier = new HashMap<>();
        propagator.inject(span.context(), carrier, Map::put);
        return carrier.get(TRACEPARENT);
    }

    /** Runs one attempt in a span that continues the delivery's stored trace (if any). */
    void attemptInSpan(WebhookDelivery delivery, Runnable attempt) {
        if (delivery.getTraceParent() == null) {
            attempt.run();
            return;
        }
        Span span = propagator.extract(Map.of(TRACEPARENT, delivery.getTraceParent()), Map::get)
                .name("webhook delivery")
                .tag("payflow.event_type", delivery.getEventType())
                .start();
        try (Tracer.SpanInScope scope = tracer.withSpan(span)) {
            attempt.run();
            span.tag("payflow.webhook.status", delivery.getStatus().name());
            span.tag("payflow.webhook.attempt", Integer.toString(delivery.getAttemptCount()));
        } finally {
            span.end();
        }
    }
}
