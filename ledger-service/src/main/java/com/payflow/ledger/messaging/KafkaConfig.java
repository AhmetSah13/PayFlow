package com.payflow.ledger.messaging;

import java.time.Duration;

import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.common.TopicPartition;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.ConsumerAwareRecordRecoverer;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.util.backoff.ExponentialBackOff;

import com.payflow.contracts.Topics;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;

/**
 * Topics are created explicitly (broker auto-creation is disabled). Consumer errors: temporary failures are
 * retried with exponential back-off, {@link InvalidEventException} is not retried; afterwards the record goes to
 * the dead letter topic. If publishing to the DLT fails, the record is not committed and is redelivered.
 */
@Configuration
class KafkaConfig {

    private final int replicationFactor;

    KafkaConfig(@Value("${payflow.kafka.replication-factor:1}") int replicationFactor) {
        this.replicationFactor = replicationFactor;
    }

    @Bean
    NewTopic paymentEventsTopic() {
        return topic(Topics.PAYMENT_EVENTS);
    }

    @Bean
    NewTopic ledgerEventsTopic() {
        return topic(Topics.LEDGER_EVENTS);
    }

    @Bean
    NewTopic paymentEventsDeadLetterTopic() {
        return topic(Topics.deadLetterTopic(Topics.PAYMENT_EVENTS));
    }

    @Bean
    DefaultErrorHandler kafkaErrorHandler(KafkaTemplate<String, String> kafkaTemplate, MeterRegistry meterRegistry,
            @Value("${payflow.kafka.retry.initial-interval:1s}") Duration initialInterval,
            @Value("${payflow.kafka.retry.multiplier:2.0}") double multiplier,
            @Value("${payflow.kafka.retry.max-interval:10s}") Duration maxInterval,
            @Value("${payflow.kafka.retry.max-attempts:5}") int maxAttempts,
            @Value("${payflow.kafka.dead-letter.send-timeout:10s}") Duration deadLetterSendTimeout) {
        DeadLetterPublishingRecoverer recoverer = new DeadLetterPublishingRecoverer(kafkaTemplate,
                (record, exception) -> new TopicPartition(Topics.deadLetterTopic(record.topic()), record.partition()));
        recoverer.setFailIfSendResultIsError(true);
        recoverer.setWaitForSendResultTimeout(deadLetterSendTimeout);

        ExponentialBackOff backOff = new ExponentialBackOff(initialInterval.toMillis(), multiplier);
        backOff.setMaxInterval(maxInterval.toMillis());
        backOff.setMaxAttempts(maxAttempts);

        DefaultErrorHandler errorHandler = new DefaultErrorHandler(countingPublished(recoverer, meterRegistry),
                backOff);
        errorHandler.addNotRetryableExceptions(InvalidEventException.class);
        return errorHandler;
    }

    /**
     * Counts records whose dead letter publication was acknowledged; the recoverer throws (and nothing is counted)
     * if it was not. Labels: source topic and a fixed reason, never record keys or event ids.
     */
    private static ConsumerAwareRecordRecoverer countingPublished(DeadLetterPublishingRecoverer recoverer,
            MeterRegistry meterRegistry) {
        return (record, consumer, exception) -> {
            recoverer.accept(record, consumer, exception);
            Counter.builder("payflow.kafka.dead.letter.published")
                    .description("Records published to a dead letter topic (process-local, since service start)")
                    .tag("topic", record.topic())
                    .tag("reason", isInvalidEvent(exception) ? "invalid_event" : "retries_exhausted")
                    .register(meterRegistry)
                    .increment();
        };
    }

    private static boolean isInvalidEvent(Throwable exception) {
        for (Throwable cause = exception; cause != null; cause = cause.getCause()) {
            if (cause instanceof InvalidEventException) {
                return true;
            }
        }
        return false;
    }

    private NewTopic topic(String name) {
        return TopicBuilder.name(name).partitions(Topics.PARTITIONS).replicas(replicationFactor).build();
    }
}
