package com.payflow.ledger.posting;

import java.util.Map;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.MDC;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

import com.payflow.contracts.EventTypes;
import com.payflow.contracts.Topics;
import com.payflow.contracts.payment.PaymentAuthorized;
import com.payflow.contracts.payment.RefundRequested;
import com.payflow.ledger.messaging.EventReader;

import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;

/** Consumes payment events; only authorizations and refund requests concern the ledger, the rest are skipped. */
@Component
class PaymentEventsListener {

    private static final Map<String, Class<?>> HANDLED_TYPES = Map.of(
            EventTypes.PAYMENT_AUTHORIZED, PaymentAuthorized.class,
            EventTypes.REFUND_REQUESTED, RefundRequested.class);

    private static final String CORRELATION_ID_MDC_KEY = "correlationId";
    private static final String CORRELATION_ID_TAG = "payflow.correlation_id";

    private final EventReader reader;
    private final PaymentEventsHandler handler;
    private final Tracer tracer;

    PaymentEventsListener(EventReader reader, PaymentEventsHandler handler, Tracer tracer) {
        this.reader = reader;
        this.handler = handler;
        this.tracer = tracer;
    }

    @KafkaListener(topics = Topics.PAYMENT_EVENTS)
    void onMessage(ConsumerRecord<String, String> record) {
        reader.read(record.value(), HANDLED_TYPES).ifPresent(event -> {
            // Business correlation id (payment or refund id) for logs and trace search; the trace id is separate.
            String correlationId = event.correlationId().toString();
            Span span = tracer.currentSpan();
            if (span != null) {
                span.tag(CORRELATION_ID_TAG, correlationId);
            }
            try (MDC.MDCCloseable ignored = MDC.putCloseable(CORRELATION_ID_MDC_KEY, correlationId)) {
                handler.handle(record.key(), event);
            }
        });
    }
}
