package com.payflow.payment.saga;

import java.util.Map;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.MDC;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

import com.payflow.contracts.EventTypes;
import com.payflow.contracts.Topics;
import com.payflow.contracts.ledger.LedgerPosted;
import com.payflow.contracts.ledger.LedgerRejected;
import com.payflow.contracts.ledger.RefundLedgerPosted;
import com.payflow.contracts.ledger.RefundLedgerRejected;
import com.payflow.payment.messaging.EventReader;

import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;

/** Consumes ledger outcomes (consumer group = {@code spring.kafka.consumer.group-id}). */
@Component
class LedgerEventsListener {

    private static final Map<String, Class<?>> HANDLED_TYPES = Map.of(
            EventTypes.LEDGER_POSTED, LedgerPosted.class,
            EventTypes.LEDGER_REJECTED, LedgerRejected.class,
            EventTypes.REFUND_LEDGER_POSTED, RefundLedgerPosted.class,
            EventTypes.REFUND_LEDGER_REJECTED, RefundLedgerRejected.class);

    private static final String CORRELATION_ID_MDC_KEY = "correlationId";
    private static final String CORRELATION_ID_TAG = "payflow.correlation_id";

    private final EventReader reader;
    private final LedgerOutcomeHandler handler;
    private final Tracer tracer;

    LedgerEventsListener(EventReader reader, LedgerOutcomeHandler handler, Tracer tracer) {
        this.reader = reader;
        this.handler = handler;
        this.tracer = tracer;
    }

    @KafkaListener(topics = Topics.LEDGER_EVENTS)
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
