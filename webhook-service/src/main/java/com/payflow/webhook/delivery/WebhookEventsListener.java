package com.payflow.webhook.delivery;

import java.util.Map;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.MDC;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

import com.payflow.contracts.EventTypes;
import com.payflow.contracts.Topics;
import com.payflow.contracts.payment.PaymentFailed;
import com.payflow.contracts.payment.PaymentSucceeded;
import com.payflow.contracts.payment.RefundFailed;
import com.payflow.contracts.payment.RefundSucceeded;
import com.payflow.webhook.messaging.EventReader;

import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;

/** Consumes final payment and refund events; intermediate events are skipped. */
@Component
class WebhookEventsListener {

    private static final Map<String, Class<?>> FINAL_EVENT_TYPES = Map.of(
            EventTypes.PAYMENT_SUCCEEDED, PaymentSucceeded.class,
            EventTypes.PAYMENT_FAILED, PaymentFailed.class,
            EventTypes.REFUND_SUCCEEDED, RefundSucceeded.class,
            EventTypes.REFUND_FAILED, RefundFailed.class);

    private static final String CORRELATION_ID_MDC_KEY = "correlationId";
    private static final String CORRELATION_ID_TAG = "payflow.correlation_id";

    private final EventReader reader;
    private final DeliveryRecorder recorder;
    private final Tracer tracer;

    WebhookEventsListener(EventReader reader, DeliveryRecorder recorder, Tracer tracer) {
        this.reader = reader;
        this.recorder = recorder;
        this.tracer = tracer;
    }

    @KafkaListener(topics = Topics.PAYMENT_EVENTS)
    void onMessage(ConsumerRecord<String, String> record) {
        reader.read(record.value(), FINAL_EVENT_TYPES).ifPresent(event -> {
            // Business correlation id (payment or refund id) for logs and trace search; the trace id is separate.
            String correlationId = event.correlationId().toString();
            Span span = tracer.currentSpan();
            if (span != null) {
                span.tag(CORRELATION_ID_TAG, correlationId);
            }
            try (MDC.MDCCloseable ignored = MDC.putCloseable(CORRELATION_ID_MDC_KEY, correlationId)) {
                recorder.record(record.key(), event);
            }
        });
    }
}
