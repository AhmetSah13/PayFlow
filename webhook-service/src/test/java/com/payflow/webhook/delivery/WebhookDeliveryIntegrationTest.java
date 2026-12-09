package com.payflow.webhook.delivery;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.ok;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.serverError;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MockMvc;

import com.github.tomakehurst.wiremock.stubbing.Scenario;
import com.github.tomakehurst.wiremock.verification.LoggedRequest;
import com.payflow.contracts.EventEnvelope;
import com.payflow.contracts.EventTypes;
import com.payflow.contracts.Topics;
import com.payflow.contracts.payment.PaymentAuthorized;
import com.payflow.contracts.payment.PaymentSucceeded;
import com.payflow.contracts.payment.RefundSucceeded;
import com.payflow.webhook.support.IntegrationTestBase;
import com.payflow.webhook.support.KafkaTestSupport;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class WebhookDeliveryIntegrationTest extends IntegrationTestBase {

    @Autowired
    private WebhookDeliveryRepository deliveries;
    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private JsonMapper jsonMapper;

    @Test
    void finalEventIsDeliveredOnceWithVerifiableSignature() throws Exception {
        RECEIVER.stubFor(post(RECEIVER_PATH).willReturn(ok()));
        UUID paymentId = UUID.randomUUID();
        UUID merchantId = UUID.randomUUID();
        UUID authorizedEventId = UUID.randomUUID();
        UUID succeededEventId = UUID.randomUUID();

        // An intermediate event is not a webhook; the final event is sent twice (Kafka redelivery).
        send(paymentId, envelope(authorizedEventId, EventTypes.PAYMENT_AUTHORIZED, paymentId, merchantId,
                new PaymentAuthorized(paymentId, new BigDecimal("1250.00"), "TRY")));
        String succeeded = envelope(succeededEventId, EventTypes.PAYMENT_SUCCEEDED, paymentId, merchantId,
                new PaymentSucceeded(paymentId, new BigDecimal("1250.00"), "TRY"));
        send(paymentId, succeeded);
        send(paymentId, succeeded);

        WebhookDelivery delivery = awaitStatus(succeededEventId, DeliveryStatus.SUCCEEDED);
        assertThat(delivery.getAttemptCount()).isEqualTo(1);
        assertThat(delivery.getLastResponseStatus()).isEqualTo(200);
        assertThat(delivery.getMerchantId()).isEqualTo(merchantId);
        // A marker event after the duplicate, on the same partition, proves the duplicate was consumed.
        UUID markerEventId = sendRefundSucceeded(paymentId, merchantId);
        awaitStatus(markerEventId, DeliveryStatus.SUCCEEDED);
        assertThat(deliveries.findByEventId(succeededEventId)).hasSize(1);
        assertThat(deliveries.findByEventId(authorizedEventId)).isEmpty();

        List<LoggedRequest> requests = RECEIVER.findAll(postRequestedFor(urlEqualTo(RECEIVER_PATH))
                .withHeader(WebhookSigner.EVENT_ID_HEADER, equalTo(succeededEventId.toString())));
        assertThat(requests).hasSize(1);
        LoggedRequest request = requests.getFirst();
        String rawBody = request.getBodyAsString();
        long timestamp = Long.parseLong(request.getHeader(WebhookSigner.TIMESTAMP_HEADER));
        assertThat(Math.abs(Instant.now().getEpochSecond() - timestamp)).isLessThan(60);
        assertThat(request.getHeader(WebhookSigner.SIGNATURE_HEADER))
                .isEqualTo(WebhookSigner.sign(SIGNING_SECRET, timestamp, rawBody));
        // The event id header matches the signed body, so receivers can deduplicate on it safely.
        JsonNode body = jsonMapper.readTree(rawBody);
        assertThat(body.path("id").asString()).isEqualTo(succeededEventId.toString());
        assertThat(body.path("type").asString()).isEqualTo(EventTypes.PAYMENT_SUCCEEDED);
        assertThat(body.path("data").path("paymentId").asString()).isEqualTo(paymentId.toString());
    }

    @Test
    void failedAttemptIsRetriedWithIdenticalSignedBodyUntilSuccess() throws Exception {
        UUID paymentId = UUID.randomUUID();
        UUID eventId = UUID.randomUUID();
        String scenario = "retry-" + eventId;
        RECEIVER.stubFor(post(RECEIVER_PATH).withHeader(WebhookSigner.EVENT_ID_HEADER, equalTo(eventId.toString()))
                .inScenario(scenario).whenScenarioStateIs(Scenario.STARTED)
                .willReturn(serverError()).willSetStateTo("recovered"));
        RECEIVER.stubFor(post(RECEIVER_PATH).withHeader(WebhookSigner.EVENT_ID_HEADER, equalTo(eventId.toString()))
                .inScenario(scenario).whenScenarioStateIs("recovered")
                .willReturn(ok()));

        send(paymentId, envelope(eventId, EventTypes.PAYMENT_SUCCEEDED, paymentId, UUID.randomUUID(),
                new PaymentSucceeded(paymentId, new BigDecimal("10.00"), "TRY")));

        WebhookDelivery delivery = awaitStatus(eventId, DeliveryStatus.SUCCEEDED);
        assertThat(delivery.getAttemptCount()).isEqualTo(2);
        List<LoggedRequest> attempts = RECEIVER.findAll(postRequestedFor(urlEqualTo(RECEIVER_PATH))
                .withHeader(WebhookSigner.EVENT_ID_HEADER, equalTo(eventId.toString())));
        assertThat(attempts).hasSize(2);
        assertThat(attempts.get(1).getBodyAsString()).isEqualTo(attempts.get(0).getBodyAsString());
    }

    @Test
    void deliveryFailsAfterBoundedAttemptsAndRedirectsAreNotFollowed() throws Exception {
        UUID paymentId = UUID.randomUUID();
        UUID eventId = UUID.randomUUID();
        RECEIVER.stubFor(post(RECEIVER_PATH).withHeader(WebhookSigner.EVENT_ID_HEADER, equalTo(eventId.toString()))
                .willReturn(aResponse().withStatus(302).withHeader("Location", RECEIVER.baseUrl() + "/elsewhere")));

        send(paymentId, envelope(eventId, EventTypes.PAYMENT_SUCCEEDED, paymentId, UUID.randomUUID(),
                new PaymentSucceeded(paymentId, new BigDecimal("10.00"), "TRY")));

        WebhookDelivery delivery = awaitStatus(eventId, DeliveryStatus.FAILED);
        assertThat(delivery.getAttemptCount()).isEqualTo(3);
        assertThat(delivery.getLastResponseStatus()).isEqualTo(302);
        assertThat(delivery.getNextAttemptAt()).isNull();
        RECEIVER.verify(0, postRequestedFor(urlEqualTo("/elsewhere")));
    }

    @Test
    void deliveryHistoryIsScopedToTheCallersMerchant() throws Exception {
        RECEIVER.stubFor(post(RECEIVER_PATH).willReturn(ok()));
        TestMerchant owner = activeMerchant();
        TestMerchant other = activeMerchant();
        UUID paymentId = UUID.randomUUID();
        UUID eventId = UUID.randomUUID();
        send(paymentId, envelope(eventId, EventTypes.PAYMENT_SUCCEEDED, paymentId, owner.merchantId(),
                new PaymentSucceeded(paymentId, new BigDecimal("10.00"), "TRY")));
        awaitStatus(eventId, DeliveryStatus.SUCCEEDED);

        mockMvc.perform(get("/api/v1/webhooks/deliveries").with(owner.auth()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.content[0].eventId").value(eventId.toString()))
                .andExpect(jsonPath("$.content[0].status").value("SUCCEEDED"))
                .andExpect(jsonPath("$.content[0].payload").doesNotExist());
        mockMvc.perform(get("/api/v1/webhooks/deliveries").with(other.auth()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(0));
        mockMvc.perform(get("/api/v1/webhooks/deliveries"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void malformedEventGoesToDeadLetterTopicWithoutDelivery() {
        UUID paymentId = UUID.randomUUID();
        String malformed = "garbage-" + UUID.randomUUID();
        send(paymentId, malformed);

        KafkaTestSupport.awaitRecord(KAFKA.getBootstrapServers(), Topics.deadLetterTopic(Topics.PAYMENT_EVENTS),
                r -> malformed.equals(r.value()));
    }

    // --- helpers ---

    private UUID sendRefundSucceeded(UUID paymentId, UUID merchantId) {
        UUID eventId = UUID.randomUUID();
        UUID refundId = UUID.randomUUID();
        send(paymentId, envelope(eventId, EventTypes.REFUND_SUCCEEDED, refundId, merchantId,
                new RefundSucceeded(refundId, paymentId, new BigDecimal("1250.00"), "TRY")));
        return eventId;
    }

    private WebhookDelivery awaitStatus(UUID eventId, DeliveryStatus status) {
        await().atMost(Duration.ofSeconds(30)).until(() -> deliveries.findByEventId(eventId).stream()
                .anyMatch(delivery -> delivery.getStatus() == status));
        return deliveries.findByEventId(eventId).getFirst();
    }

    private String envelope(UUID eventId, String type, UUID aggregateId, UUID merchantId, Object payload) {
        return jsonMapper.writeValueAsString(new EventEnvelope<>(eventId, type, EventTypes.SCHEMA_VERSION, aggregateId,
                merchantId, aggregateId, Instant.now(), payload));
    }

    private static void send(UUID paymentId, String value) {
        KafkaTestSupport.send(KAFKA.getBootstrapServers(), Topics.PAYMENT_EVENTS, paymentId.toString(), value);
    }
}
