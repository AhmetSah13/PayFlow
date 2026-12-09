package com.payflow.payment.outbox;

import java.util.HashMap;
import java.util.Map;
import java.util.function.BooleanSupplier;

import org.springframework.stereotype.Component;

import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import io.micrometer.tracing.propagation.Propagator;

/**
 * Carries the trace context across the outbox. The W3C {@code traceparent} of the transaction that writes an event
 * is stored with the event; the scheduled publisher later continues that trace, so the Kafka producer span (and
 * everything downstream) belongs to the trace of the originating request or consumed event.
 * <p>
 * This is trace context only. The business correlation id stays in the event envelope.
 */
@Component
class OutboxTracing {

    private static final String TRACEPARENT = "traceparent";

    private final Tracer tracer;
    private final Propagator propagator;

    OutboxTracing(Tracer tracer, Propagator propagator) {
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

    /**
     * Runs {@code send} in an "outbox publish" span that continues the event's stored trace. Events without a
     * stored trace context are sent as they are (the producer span then starts a new trace).
     */
    boolean publishInSpan(OutboxEvent event, BooleanSupplier send) {
        if (event.getTraceParent() == null) {
            return send.getAsBoolean();
        }
        Span span = propagator.extract(Map.of(TRACEPARENT, event.getTraceParent()), Map::get)
                .name("outbox publish")
                .tag("payflow.event_type", event.getEventType())
                .tag("payflow.aggregate_id", event.getAggregateId().toString())
                .start();
        try (Tracer.SpanInScope scope = tracer.withSpan(span)) {
            boolean published = send.getAsBoolean();
            span.tag("payflow.outbox.published", Boolean.toString(published));
            return published;
        } finally {
            span.end();
        }
    }
}
