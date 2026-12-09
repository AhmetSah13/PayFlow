package com.payflow.payment.outbox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Duration;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import com.jayway.jsonpath.JsonPath;
import com.payflow.contracts.Topics;
import com.payflow.payment.support.IntegrationTestBase;
import com.payflow.payment.support.KafkaTestSupport;

/**
 * Broker outage: the API keeps accepting payments (the event is only stored in the outbox), nothing is marked
 * published without a broker acknowledgement, and pending events are delivered once the broker is back.
 * The publisher reads its work from the database, which is also what makes pending events survive a restart.
 */
class OutboxRecoveryIntegrationTest extends IntegrationTestBase {

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private OutboxEventRepository outbox;
    @Autowired
    private OutboxPublisher publisher;

    @Test
    void eventsStayPendingDuringBrokerOutageAndArePublishedAfterRecovery() throws Exception {
        TestMerchant merchant = activeMerchant();
        KAFKA.getDockerClient().pauseContainerCmd(KAFKA.getContainerId()).exec();
        UUID paymentId;
        try {
            String body = mockMvc.perform(post("/api/v1/payments").with(merchant.auth())
                            .header("Idempotency-Key", "outage-" + UUID.randomUUID())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"amount\": 10.00, \"currency\": \"TRY\", \"paymentMethod\": \"pm_test_success\"}"))
                    .andExpect(status().isAccepted())
                    .andReturn().getResponse().getContentAsString();
            paymentId = UUID.fromString(JsonPath.read(body, "$.id"));

            assertThat(publisher.publishPending()).isZero();
            List<OutboxEvent> events = outbox.findByAggregateIdOrderBySequenceNumber(paymentId);
            assertThat(events).singleElement().extracting(OutboxEvent::getPublishedAt).isNull();
        } finally {
            KAFKA.getDockerClient().unpauseContainerCmd(KAFKA.getContainerId()).exec();
        }

        UUID eventId = outbox.findByAggregateIdOrderBySequenceNumber(paymentId).getFirst().getId();
        await().atMost(Duration.ofSeconds(60))
                .until(() -> outbox.findById(eventId).orElseThrow().getPublishedAt() != null);
        KafkaTestSupport.awaitRecord(KAFKA.getBootstrapServers(), Topics.PAYMENT_EVENTS,
                r -> r.value().contains(eventId.toString()));
    }
}
