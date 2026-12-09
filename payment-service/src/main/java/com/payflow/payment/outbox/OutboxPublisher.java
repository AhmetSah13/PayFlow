package com.payflow.payment.outbox;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;

import org.apache.kafka.clients.producer.ProducerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Polls the outbox and publishes pending events in {@code sequence_number} order. An event is marked published
 * only after the broker acknowledged it ({@code acks=all}). On the first failure the batch stops, so later events
 * of the same payment are not published ahead of an earlier one; everything left pending is retried on the next
 * run, including after a restart. Each send continues the trace stored with the event ({@link OutboxTracing}).
 * <p>
 * Delivery is at-least-once: a crash between the broker acknowledgement and the commit of {@code published_at}
 * re-sends the event with the same event id, and consumers deduplicate it. Designed for a single publisher
 * instance per service; {@code SKIP LOCKED} only prevents two instances from sending the same rows concurrently,
 * it does not preserve ordering across instances.
 */
@Component
public class OutboxPublisher {

    private static final Logger log = LoggerFactory.getLogger(OutboxPublisher.class);

    private final OutboxEventRepository events;
    private final KafkaTemplate<String, String> kafkaTemplate;
    private final TransactionTemplate transaction;
    private final Clock clock;
    private final int batchSize;
    private final Duration sendTimeout;
    private final OutboxTracing tracing;

    OutboxPublisher(OutboxEventRepository events, KafkaTemplate<String, String> kafkaTemplate,
            TransactionTemplate transaction, Clock clock, OutboxTracing tracing,
            @Value("${payflow.outbox.batch-size:50}") int batchSize,
            @Value("${payflow.outbox.send-timeout:10s}") Duration sendTimeout) {
        this.events = events;
        this.kafkaTemplate = kafkaTemplate;
        this.transaction = transaction;
        this.clock = clock;
        this.batchSize = batchSize;
        this.sendTimeout = sendTimeout;
        this.tracing = tracing;
    }

    @Scheduled(fixedDelayString = "${payflow.outbox.poll-interval-ms:500}")
    void publishScheduled() {
        try {
            publishPending();
        } catch (RuntimeException e) {
            // E.g. the database is unavailable; the next run retries.
            log.warn("Outbox publication run failed: {}", e.toString());
        }
    }

    /** Publishes one batch and returns the number of events confirmed by the broker. */
    public int publishPending() {
        Integer published = transaction.execute(status -> {
            List<OutboxEvent> batch = events.lockNextBatch(batchSize);
            int count = 0;
            for (OutboxEvent event : batch) {
                if (!tracing.publishInSpan(event, () -> send(event))) {
                    break;
                }
                event.markPublished(clock.instant());
                count++;
            }
            return count;
        });
        return published == null ? 0 : published;
    }

    private boolean send(OutboxEvent event) {
        try {
            kafkaTemplate.send(new ProducerRecord<>(event.getTopic(), event.getMessageKey(), event.getPayload()))
                    .get(sendTimeout.toMillis(), TimeUnit.MILLISECONDS);
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        } catch (Exception e) {
            log.warn("Kafka did not acknowledge outbox event {} ({}); it stays pending: {}", event.getId(),
                    event.getEventType(), e.toString());
            return false;
        }
    }
}
