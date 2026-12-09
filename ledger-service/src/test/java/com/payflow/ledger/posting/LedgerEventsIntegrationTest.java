package com.payflow.ledger.posting;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import com.payflow.contracts.EventEnvelope;
import com.payflow.contracts.EventTypes;
import com.payflow.contracts.Topics;
import com.payflow.contracts.payment.PaymentAuthorized;
import com.payflow.contracts.payment.RefundRequested;
import com.payflow.ledger.journal.LedgerService;
import com.payflow.ledger.support.Concurrently;
import com.payflow.ledger.support.Concurrently.Outcome;
import com.payflow.ledger.support.IntegrationTestBase;
import com.payflow.ledger.support.KafkaTestSupport;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Ledger Service side of the saga against a real broker. The test plays Payment Service: it publishes payment
 * events and reads the ledger outcomes. Ledger tables are immutable, so every test uses fresh identifiers.
 */
class LedgerEventsIntegrationTest extends IntegrationTestBase {

    @Autowired
    private PaymentEventsHandler handler;
    @Autowired
    private LedgerService ledger;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private JsonMapper jsonMapper;

    @Test
    void authorizedPaymentIsPostedAsBalancedJournalAndConfirmed() throws Exception {
        UUID paymentId = UUID.randomUUID();
        UUID merchantId = UUID.randomUUID();
        UUID correlationId = paymentId;

        send(paymentId, envelope(UUID.randomUUID(), EventTypes.PAYMENT_AUTHORIZED, paymentId, merchantId,
                new PaymentAuthorized(paymentId, new BigDecimal("1250.00"), "TRY")));

        JsonNode posted = awaitLedgerEvent(paymentId, EventTypes.LEDGER_POSTED);
        assertThat(posted.path("correlationId").asString()).isEqualTo(correlationId.toString());
        assertThat(posted.path("merchantId").asString()).isEqualTo(merchantId.toString());
        JsonNode payload = posted.path("payload");
        assertThat(payload.path("amount").decimalValue()).isEqualByComparingTo("1250.00");
        assertThat(payload.path("fee").decimalValue()).isEqualByComparingTo("25.00");
        assertThat(payload.path("netAmount").decimalValue()).isEqualByComparingTo("1225.00");

        // Balanced: debits equal credits; the merchant is owed amount minus fee.
        assertThat(jdbc.queryForObject("""
                select sum(case when e.direction = 'DEBIT' then e.amount else -e.amount end)
                from journal_entries e join journals j on j.id = e.journal_id where j.payment_id = ?""",
                BigDecimal.class, paymentId)).isEqualByComparingTo("0");
        assertThat(ledger.merchantPayableBalance(merchantId)).isEqualByComparingTo("1225.00");
    }

    @Test
    void repeatedAndConcurrentDeliveriesOfOneEventPostOnce() throws Exception {
        UUID paymentId = UUID.randomUUID();
        UUID merchantId = UUID.randomUUID();
        EventEnvelope<PaymentAuthorized> event = new EventEnvelope<>(UUID.randomUUID(), EventTypes.PAYMENT_AUTHORIZED,
                EventTypes.SCHEMA_VERSION, paymentId, merchantId, paymentId, Instant.now(),
                new PaymentAuthorized(paymentId, new BigDecimal("100.00"), "TRY"));

        List<Outcome<Boolean>> outcomes = Concurrently.run(8, i -> () -> {
            handler.handle(paymentId.toString(), event);
            return true;
        });
        assertThat(outcomes).allSatisfy(outcome -> assertThat(outcome.error()).isNull());

        // The same message redelivered through Kafka, then a marker event to know the first one was consumed.
        String json = jsonMapper.writeValueAsString(event);
        send(paymentId, json);
        send(paymentId, json);
        UUID refundId = UUID.randomUUID();
        send(paymentId, envelope(UUID.randomUUID(), EventTypes.REFUND_REQUESTED, refundId, merchantId,
                new RefundRequested(refundId, paymentId, new BigDecimal("100.00"), "TRY")));
        awaitLedgerEvent(paymentId, EventTypes.REFUND_LEDGER_POSTED);

        assertThat(count("select count(*) from journals where payment_id = ? and journal_type = 'PAYMENT'", paymentId))
                .isEqualTo(1);
        assertThat(count("select count(*) from processed_events where event_id = ?", event.eventId())).isEqualTo(1);
        assertThat(count("select count(*) from outbox_events where aggregate_id = ? and event_type = 'LedgerPosted'",
                paymentId)).isEqualTo(1);
        assertThat(ledger.merchantPayableBalance(merchantId)).isEqualByComparingTo("0");
    }

    @Test
    void definitiveRejectionPublishesLedgerRejectedWithoutJournal() throws Exception {
        UUID paymentId = UUID.randomUUID();

        // Deterministic business rejection: an amount with more than two decimals is never rounded.
        send(paymentId, envelope(UUID.randomUUID(), EventTypes.PAYMENT_AUTHORIZED, paymentId, UUID.randomUUID(),
                new PaymentAuthorized(paymentId, new BigDecimal("1250.005"), "TRY")));

        JsonNode rejected = awaitLedgerEvent(paymentId, EventTypes.LEDGER_REJECTED);
        assertThat(rejected.path("payload").path("reason").asString()).isEqualTo("INVALID_AMOUNT");
        assertThat(count("select count(*) from journals where payment_id = ?", paymentId)).isZero();
    }

    @Test
    void refundReversesOriginalJournalOnceAndRejectsSecondReversal() throws Exception {
        UUID paymentId = UUID.randomUUID();
        UUID merchantId = UUID.randomUUID();
        ledger.recordPayment(new LedgerService.PaymentPosting(paymentId, merchantId, new BigDecimal("1250.00"), "TRY"));

        UUID refundId = UUID.randomUUID();
        send(paymentId, envelope(UUID.randomUUID(), EventTypes.REFUND_REQUESTED, refundId, merchantId,
                new RefundRequested(refundId, paymentId, new BigDecimal("1250.00"), "TRY")));
        JsonNode posted = awaitLedgerEvent(paymentId, EventTypes.REFUND_LEDGER_POSTED);
        assertThat(posted.path("aggregateId").asString()).isEqualTo(refundId.toString());
        assertThat(posted.path("payload").path("amount").decimalValue()).isEqualByComparingTo("1250.00");
        // Fee included: the merchant balance returns exactly to zero.
        assertThat(ledger.merchantPayableBalance(merchantId)).isEqualByComparingTo("0");

        UUID secondRefundId = UUID.randomUUID();
        send(paymentId, envelope(UUID.randomUUID(), EventTypes.REFUND_REQUESTED, secondRefundId, merchantId,
                new RefundRequested(secondRefundId, paymentId, new BigDecimal("1250.00"), "TRY")));
        JsonNode rejected = awaitLedgerEvent(paymentId, EventTypes.REFUND_LEDGER_REJECTED);
        assertThat(rejected.path("payload").path("reason").asString()).isEqualTo("ALREADY_REVERSED");
        assertThat(count("select count(*) from journals where payment_id = ? and journal_type = 'REFUND_REVERSAL'",
                paymentId)).isEqualTo(1);
    }

    @Test
    void invalidAndConflictingMessagesGoToDeadLetterTopicWithoutLedgerChanges() throws Exception {
        UUID paymentId = UUID.randomUUID();
        UUID merchantId = UUID.randomUUID();
        ledger.recordPayment(new LedgerService.PaymentPosting(paymentId, merchantId, new BigDecimal("50.00"), "TRY"));

        String malformed = "{\"eventType\": broken " + UUID.randomUUID();
        send(paymentId, malformed);
        // A second authorization for an already posted payment with another amount is not a business rejection
        // (that would fail a payment whose journal exists): it is an invalid message.
        String conflicting = envelope(UUID.randomUUID(), EventTypes.PAYMENT_AUTHORIZED, paymentId, merchantId,
                new PaymentAuthorized(paymentId, new BigDecimal("60.00"), "TRY"));
        send(paymentId, conflicting);

        String deadLetterTopic = Topics.deadLetterTopic(Topics.PAYMENT_EVENTS);
        ConsumerRecord<String, String> dead = KafkaTestSupport.awaitRecord(KAFKA.getBootstrapServers(),
                deadLetterTopic, r -> malformed.equals(r.value()));
        assertThat(dead.headers().lastHeader("kafka_dlt-exception-message")).isNotNull();
        KafkaTestSupport.awaitRecord(KAFKA.getBootstrapServers(), deadLetterTopic, r -> conflicting.equals(r.value()));

        assertThat(count("select count(*) from outbox_events where aggregate_id = ?", paymentId)).isZero();
        assertThat(ledger.merchantPayableBalance(merchantId)).isEqualByComparingTo("49.00");
    }

    // --- helpers ---

    private String envelope(UUID eventId, String type, UUID aggregateId, UUID merchantId, Object payload) {
        UUID correlationId = aggregateId;
        return jsonMapper.writeValueAsString(new EventEnvelope<>(eventId, type, EventTypes.SCHEMA_VERSION, aggregateId,
                merchantId, correlationId, Instant.now(), payload));
    }

    private static void send(UUID paymentId, String value) {
        KafkaTestSupport.send(KAFKA.getBootstrapServers(), Topics.PAYMENT_EVENTS, paymentId.toString(), value);
    }

    private JsonNode awaitLedgerEvent(UUID paymentId, String eventType) {
        ConsumerRecord<String, String> record = KafkaTestSupport.awaitRecord(KAFKA.getBootstrapServers(),
                Topics.LEDGER_EVENTS, r -> paymentId.toString().equals(r.key())
                        && r.value().contains("\"eventType\":\"" + eventType + "\""));
        return jsonMapper.readTree(record.value());
    }

    private long count(String sql, Object parameter) {
        return jdbc.queryForObject(sql, Long.class, parameter);
    }
}
