package com.payflow.payment.saga;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.header.Header;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import com.jayway.jsonpath.JsonPath;
import com.payflow.contracts.EventEnvelope;
import com.payflow.contracts.EventTypes;
import com.payflow.contracts.Topics;
import com.payflow.contracts.ledger.LedgerPosted;
import com.payflow.contracts.ledger.LedgerRejected;
import com.payflow.contracts.ledger.RefundLedgerPosted;
import com.payflow.contracts.ledger.RefundLedgerRejected;
import com.payflow.payment.messaging.ProcessedEventRepository;
import com.payflow.payment.outbox.OutboxEvent;
import com.payflow.payment.outbox.OutboxEventRepository;
import com.payflow.payment.payment.Payment;
import com.payflow.payment.payment.PaymentRepository;
import com.payflow.payment.payment.PaymentStatus;
import com.payflow.payment.provider.AuthorizationStatus;
import com.payflow.payment.provider.SimulatedAuthorizationRepository;
import com.payflow.payment.refund.Refund;
import com.payflow.payment.refund.RefundRepository;
import com.payflow.payment.refund.RefundStatus;
import com.payflow.payment.support.IntegrationTestBase;
import com.payflow.payment.support.KafkaTestSupport;

import io.micrometer.core.instrument.MeterRegistry;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Payment Service side of the saga against a real broker. The test plays the Ledger Service: it reads what Payment
 * Service publishes and injects ledger outcome events on {@code payflow.ledger-events}.
 */
class PaymentSagaIntegrationTest extends IntegrationTestBase {

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private PaymentRepository payments;
    @Autowired
    private RefundRepository refunds;
    @Autowired
    private SimulatedAuthorizationRepository authorizations;
    @Autowired
    private OutboxEventRepository outbox;
    @Autowired
    private ProcessedEventRepository processedEvents;
    @Autowired
    private JsonMapper jsonMapper;
    @Autowired
    private MeterRegistry meterRegistry;

    @Test
    void ledgerConfirmationCompletesPaymentOnceDespiteDuplicateAndStaleEvents() throws Exception {
        TestMerchant merchant = activeMerchant();
        UUID paymentId = createPayment(merchant, "pm_test_success");

        // PaymentAuthorized is published with the complete envelope and the payment id as key.
        ConsumerRecord<String, String> authorized = awaitEvent(Topics.PAYMENT_EVENTS, paymentId,
                EventTypes.PAYMENT_AUTHORIZED);
        JsonNode envelope = jsonMapper.readTree(authorized.value());
        assertThat(envelope.path("schemaVersion").asInt()).isEqualTo(1);
        assertThat(envelope.path("aggregateId").asString()).isEqualTo(paymentId.toString());
        assertThat(envelope.path("merchantId").asString()).isEqualTo(merchant.merchantId().toString());
        assertThat(envelope.path("correlationId").asString()).isEqualTo(paymentId.toString());
        assertThat(envelope.path("payload").path("amount").decimalValue()).isEqualByComparingTo("1250.00");
        UUID authorizedEventId = UUID.fromString(envelope.path("eventId").asString());
        OutboxEvent authorizedRow = outbox.findById(authorizedEventId).orElseThrow();
        assertThat(authorizedRow.getPublishedAt()).isNotNull();
        // The scheduled publisher continues the trace of the HTTP request that wrote the event: the record's W3C
        // traceparent header carries the trace id stored with the outbox row (format 00-<trace id>-<span id>-<flags>).
        assertThat(authorizedRow.getTraceParent()).matches("00-[0-9a-f]{32}-[0-9a-f]{16}-[0-9a-f]{2}");
        Header traceparent = authorized.headers().lastHeader("traceparent");
        assertThat(traceparent).isNotNull();
        assertThat(traceId(new String(traceparent.value()))).isEqualTo(traceId(authorizedRow.getTraceParent()));
        assertThat(payments.findById(paymentId)).get().extracting(Payment::getStatus).isEqualTo(PaymentStatus.PENDING);

        String ledgerPosted = ledgerEvent(UUID.randomUUID(), EventTypes.LEDGER_POSTED, paymentId,
                merchant.merchantId(), posted(paymentId, "1250.00"));
        sendLedgerEvent(paymentId, ledgerPosted);
        await().atMost(Duration.ofSeconds(20))
                .until(() -> payments.findById(paymentId).orElseThrow().getStatus() == PaymentStatus.SUCCEEDED);

        // Redelivery of the same event and a second confirmation with another id change nothing.
        sendLedgerEvent(paymentId, ledgerPosted);
        UUID staleEventId = UUID.randomUUID();
        sendLedgerEvent(paymentId, ledgerEvent(staleEventId, EventTypes.LEDGER_POSTED, paymentId,
                merchant.merchantId(), posted(paymentId, "1250.00")));
        await().atMost(Duration.ofSeconds(20)).until(() -> processedEvents.existsById(staleEventId));

        assertThat(eventTypes(paymentId)).containsExactly(EventTypes.PAYMENT_AUTHORIZED, EventTypes.PAYMENT_SUCCEEDED);
        awaitEvent(Topics.PAYMENT_EVENTS, paymentId, EventTypes.PAYMENT_SUCCEEDED);
    }

    @Test
    void declinedPaymentPublishesPaymentFailedAndNothingForTheLedger() throws Exception {
        UUID paymentId = createPayment(activeMerchant(), "pm_test_declined");

        assertThat(payments.findById(paymentId)).get().extracting(Payment::getStatus).isEqualTo(PaymentStatus.FAILED);
        assertThat(eventTypes(paymentId)).containsExactly(EventTypes.PAYMENT_FAILED);
        JsonNode failed = jsonMapper.readTree(awaitEvent(Topics.PAYMENT_EVENTS, paymentId, EventTypes.PAYMENT_FAILED)
                .value());
        assertThat(failed.path("payload").path("reason").asString()).isEqualTo("PAYMENT_DECLINED");
    }

    @Test
    void ledgerRejectionVoidsAuthorizationAndFailsPayment() throws Exception {
        TestMerchant merchant = activeMerchant();
        UUID paymentId = createPayment(merchant, "pm_test_success");

        sendLedgerEvent(paymentId, ledgerEvent(UUID.randomUUID(), EventTypes.LEDGER_REJECTED, paymentId,
                merchant.merchantId(), new LedgerRejected(paymentId, "INVALID_AMOUNT")));
        await().atMost(Duration.ofSeconds(20))
                .until(() -> payments.findById(paymentId).orElseThrow().getStatus() == PaymentStatus.FAILED);

        assertThat(payments.findById(paymentId).orElseThrow().getFailureReason())
                .isEqualTo("LEDGER_REJECTED:INVALID_AMOUNT");
        assertThat(authorizations.findByPaymentId(paymentId)).get()
                .extracting(a -> a.getStatus()).isEqualTo(AuthorizationStatus.VOIDED);

        // A contradictory late confirmation must not resurrect the payment.
        UUID lateEventId = UUID.randomUUID();
        sendLedgerEvent(paymentId, ledgerEvent(lateEventId, EventTypes.LEDGER_POSTED, paymentId,
                merchant.merchantId(), posted(paymentId, "1250.00")));
        await().atMost(Duration.ofSeconds(20)).until(() -> processedEvents.existsById(lateEventId));
        assertThat(payments.findById(paymentId).orElseThrow().getStatus()).isEqualTo(PaymentStatus.FAILED);
        assertThat(eventTypes(paymentId)).containsExactly(EventTypes.PAYMENT_AUTHORIZED, EventTypes.PAYMENT_FAILED);
        awaitEvent(Topics.PAYMENT_EVENTS, paymentId, EventTypes.PAYMENT_FAILED);
    }

    @Test
    void refundCompletesOnLedgerReversalAndFailsOnRejection() throws Exception {
        TestMerchant merchant = activeMerchant();

        UUID paymentId = succeededPayment(merchant);
        UUID refundId = requestRefund(merchant, paymentId);
        ConsumerRecord<String, String> requested = awaitEvent(Topics.PAYMENT_EVENTS, paymentId,
                EventTypes.REFUND_REQUESTED);
        assertThat(jsonMapper.readTree(requested.value()).path("aggregateId").asString())
                .isEqualTo(refundId.toString());
        sendLedgerEvent(paymentId, ledgerEvent(UUID.randomUUID(), EventTypes.REFUND_LEDGER_POSTED, refundId,
                merchant.merchantId(), new RefundLedgerPosted(refundId, paymentId, UUID.randomUUID(),
                        new BigDecimal("1250.00"), "TRY")));
        await().atMost(Duration.ofSeconds(20))
                .until(() -> refunds.findById(refundId).orElseThrow().getStatus() == RefundStatus.SUCCEEDED);
        awaitEvent(Topics.PAYMENT_EVENTS, paymentId, EventTypes.REFUND_SUCCEEDED);
        // The completed refund still blocks a second one.
        mockMvc.perform(refund(paymentId).with(merchant.auth())).andExpect(status().isConflict());

        UUID rejectedPaymentId = succeededPayment(merchant);
        UUID rejectedRefundId = requestRefund(merchant, rejectedPaymentId);
        sendLedgerEvent(rejectedPaymentId, ledgerEvent(UUID.randomUUID(), EventTypes.REFUND_LEDGER_REJECTED,
                rejectedRefundId, merchant.merchantId(),
                new RefundLedgerRejected(rejectedRefundId, rejectedPaymentId, "ALREADY_REVERSED")));
        await().atMost(Duration.ofSeconds(20))
                .until(() -> refunds.findById(rejectedRefundId).orElseThrow().getStatus() == RefundStatus.FAILED);
        assertThat(refunds.findById(rejectedRefundId).orElseThrow().getFailureReason())
                .isEqualTo("LEDGER_REJECTED:ALREADY_REVERSED");
        awaitEvent(Topics.PAYMENT_EVENTS, rejectedPaymentId, EventTypes.REFUND_FAILED);
    }

    @Test
    void invalidMessagesGoToDeadLetterTopicWithoutChangingState() throws Exception {
        TestMerchant merchant = activeMerchant();
        UUID paymentId = createPayment(merchant, "pm_test_success");

        double deadLetteredBefore = deadLetteredInvalidEvents();
        String malformed = "not-json-" + UUID.randomUUID();
        sendLedgerEvent(paymentId, malformed);
        // Valid JSON, but the confirming event claims another merchant owns the payment.
        UUID foreignEventId = UUID.randomUUID();
        String foreignMerchant = ledgerEvent(foreignEventId, EventTypes.LEDGER_POSTED, paymentId, UUID.randomUUID(),
                posted(paymentId, "1250.00"));
        sendLedgerEvent(paymentId, foreignMerchant);

        String deadLetterTopic = Topics.deadLetterTopic(Topics.LEDGER_EVENTS);
        KafkaTestSupport.awaitRecord(KAFKA.getBootstrapServers(), deadLetterTopic, r -> malformed.equals(r.value()));
        KafkaTestSupport.awaitRecord(KAFKA.getBootstrapServers(), deadLetterTopic,
                r -> foreignMerchant.equals(r.value()));
        assertThat(processedEvents.existsById(foreignEventId)).isFalse();
        assertThat(payments.findById(paymentId).orElseThrow().getStatus()).isEqualTo(PaymentStatus.PENDING);
        // Counted only after the DLT acknowledged the record.
        await().atMost(Duration.ofSeconds(10))
                .untilAsserted(() -> assertThat(deadLetteredInvalidEvents() - deadLetteredBefore).isEqualTo(2.0));
    }

    // --- helpers ---

    private double deadLetteredInvalidEvents() {
        var counter = meterRegistry.find("payflow.kafka.dead.letter.published")
                .tags("topic", Topics.LEDGER_EVENTS, "reason", "invalid_event").counter();
        return counter == null ? 0.0 : counter.count();
    }

    private static String traceId(String traceparent) {
        return traceparent.split("-")[1];
    }

    private UUID createPayment(TestMerchant merchant, String paymentMethod) throws Exception {
        String body = mockMvc.perform(post("/api/v1/payments").with(merchant.auth())
                        .header("Idempotency-Key", "saga-" + UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"amount": 1250.00, "currency": "TRY", "paymentMethod": "%s"}
                                """.formatted(paymentMethod)))
                .andExpect(status().isAccepted())
                .andReturn().getResponse().getContentAsString();
        return UUID.fromString(JsonPath.read(body, "$.id"));
    }

    /** A payment completed through the real saga path (authorization + ledger confirmation). */
    private UUID succeededPayment(TestMerchant merchant) throws Exception {
        UUID paymentId = createPayment(merchant, "pm_test_success");
        sendLedgerEvent(paymentId, ledgerEvent(UUID.randomUUID(), EventTypes.LEDGER_POSTED, paymentId,
                merchant.merchantId(), posted(paymentId, "1250.00")));
        await().atMost(Duration.ofSeconds(20))
                .until(() -> payments.findById(paymentId).orElseThrow().getStatus() == PaymentStatus.SUCCEEDED);
        return paymentId;
    }

    private UUID requestRefund(TestMerchant merchant, UUID paymentId) throws Exception {
        String body = mockMvc.perform(refund(paymentId).with(merchant.auth()))
                .andExpect(status().isAccepted())
                .andReturn().getResponse().getContentAsString();
        UUID refundId = UUID.fromString(JsonPath.read(body, "$.id"));
        assertThat(refunds.findById(refundId)).get().extracting(Refund::getStatus).isEqualTo(RefundStatus.PENDING);
        return refundId;
    }

    private static org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder refund(UUID paymentId) {
        return post("/api/v1/payments/{id}/refunds", paymentId).header("Idempotency-Key", "refund-" + UUID.randomUUID());
    }

    private static LedgerPosted posted(UUID paymentId, String amount) {
        BigDecimal gross = new BigDecimal(amount);
        BigDecimal fee = new BigDecimal("25.00");
        return new LedgerPosted(paymentId, UUID.randomUUID(), gross, fee, gross.subtract(fee), "TRY");
    }

    private String ledgerEvent(UUID eventId, String type, UUID aggregateId, UUID merchantId, Object payload) {
        return jsonMapper.writeValueAsString(new EventEnvelope<>(eventId, type, EventTypes.SCHEMA_VERSION, aggregateId,
                merchantId, aggregateId, Instant.now(), payload));
    }

    private static void sendLedgerEvent(UUID paymentId, String value) {
        KafkaTestSupport.send(KAFKA.getBootstrapServers(), Topics.LEDGER_EVENTS, paymentId.toString(), value);
    }

    private ConsumerRecord<String, String> awaitEvent(String topic, UUID paymentId, String eventType) {
        return KafkaTestSupport.awaitRecord(KAFKA.getBootstrapServers(), topic,
                r -> paymentId.toString().equals(r.key()) && r.value().contains("\"eventType\":\"" + eventType + "\""));
    }

    /** Outbox events of a payment and its refunds, in publication order. */
    private List<String> eventTypes(UUID paymentId) {
        return outbox.findAll().stream()
                .filter(event -> event.getMessageKey().equals(paymentId.toString()))
                .sorted(Comparator.comparing(OutboxEvent::getSequenceNumber))
                .map(OutboxEvent::getEventType)
                .toList();
    }
}
