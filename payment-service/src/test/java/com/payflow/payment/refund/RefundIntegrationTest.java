package com.payflow.payment.refund;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.support.TransactionTemplate;

import com.jayway.jsonpath.JsonPath;
import com.payflow.payment.error.ApiException;
import com.payflow.payment.payment.CreationResult;
import com.payflow.payment.payment.Payment;
import com.payflow.payment.payment.PaymentRepository;
import com.payflow.payment.support.Concurrently;
import com.payflow.payment.support.Concurrently.Outcome;
import com.payflow.payment.support.IntegrationTestBase;

/**
 * No public endpoint can complete a payment before Phase 3, so SUCCEEDED payments are created here as
 * controlled fixtures through the domain model.
 */
class RefundIntegrationTest extends IntegrationTestBase {

    private static final Instant NOW = Instant.parse("2026-12-08T10:00:00Z");

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private RefundService refundService;
    @Autowired
    private PaymentRepository payments;
    @Autowired
    private RefundRepository refunds;
    @Autowired
    private TransactionTemplate transaction;

    @Test
    void refundsSucceededPaymentInFullAndReplaysSameKey() throws Exception {
        TestMerchant merchant = activeMerchant();
        Payment payment = succeededPayment(merchant.merchantId());

        String body = mockMvc.perform(refund(payment.getId(), "refund-key").with(merchant.auth()))
                .andExpect(status().isAccepted())
                .andExpect(header().string("Idempotent-Replayed", "false"))
                .andExpect(jsonPath("$.status").value("PENDING"))
                .andExpect(jsonPath("$.amount").value(1250.00))
                .andReturn().getResponse().getContentAsString();
        String refundId = JsonPath.read(body, "$.id");

        mockMvc.perform(refund(payment.getId(), "refund-key").with(merchant.auth()))
                .andExpect(status().isAccepted())
                .andExpect(header().string("Idempotent-Replayed", "true"))
                .andExpect(jsonPath("$.id").value(refundId));
        mockMvc.perform(get("/api/v1/refunds/{id}", refundId).with(merchant.auth()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.paymentId").value(payment.getId().toString()));
    }

    @Test
    void secondRefundWithDifferentKeyIsRejected() throws Exception {
        TestMerchant merchant = activeMerchant();
        Payment payment = succeededPayment(merchant.merchantId());
        mockMvc.perform(refund(payment.getId(), "first").with(merchant.auth())).andExpect(status().isAccepted());

        mockMvc.perform(refund(payment.getId(), "second").with(merchant.auth()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.type").value("urn:payflow:problem:refund-already-exists"));
    }

    @Test
    void onlySucceededPaymentsAreRefundable() throws Exception {
        TestMerchant merchant = activeMerchant();
        Payment pending = payments.save(Payment.createPending(merchant.merchantId(), BigDecimal.TEN, "TRY",
                "pm_test_success", null, NOW));

        mockMvc.perform(refund(pending.getId(), "k").with(merchant.auth()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.type").value("urn:payflow:problem:payment-not-refundable"));
    }

    @Test
    void otherMerchantsCannotRefundOrReadRefunds() throws Exception {
        TestMerchant owner = activeMerchant();
        TestMerchant other = activeMerchant();
        Payment payment = succeededPayment(owner.merchantId());
        String body = mockMvc.perform(refund(payment.getId(), "k").with(owner.auth()))
                .andReturn().getResponse().getContentAsString();

        mockMvc.perform(refund(payment.getId(), "k").with(other.auth()))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/api/v1/refunds/{id}", (String) JsonPath.read(body, "$.id")).with(other.auth()))
                .andExpect(status().isNotFound());
    }

    @Test
    void concurrentRefundRequestsWithDifferentKeysCreateExactlyOneRefund() throws Exception {
        UUID merchantId = UUID.randomUUID();
        Payment payment = succeededPayment(merchantId);

        List<Outcome<CreationResult<Refund>>> outcomes = Concurrently.run(8,
                i -> () -> refundService.requestFullRefund(merchantId, payment.getId(), "key-" + i));

        assertThat(outcomes).filteredOn(o -> o.error() == null).hasSize(1);
        assertThat(outcomes).filteredOn(o -> o.error() != null).allSatisfy(o ->
                assertThat(o.error()).isInstanceOf(ApiException.class)
                        .extracting(e -> ((ApiException) e).code()).isEqualTo("refund-already-exists"));
        assertThat(refunds.countByPaymentId(payment.getId())).isEqualTo(1);
    }

    @Test
    void databaseAllowsOnlyOneActiveRefundPerPayment() {
        Payment payment = succeededPayment(UUID.randomUUID());
        refunds.saveAndFlush(Refund.requestFull(payment, NOW));

        // Bypasses the service checks to prove the partial unique index is the final safeguard.
        assertThatThrownBy(() -> refunds.saveAndFlush(Refund.requestFull(payment, NOW)))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void failedRefundAllowsANewAttempt() {
        UUID merchantId = UUID.randomUUID();
        Payment payment = succeededPayment(merchantId);
        Refund first = refundService.requestFullRefund(merchantId, payment.getId(), "attempt-1").resource();
        transaction.executeWithoutResult(s -> refunds.findById(first.getId()).orElseThrow()
                .markFailed("LEDGER_REJECTED", NOW));

        Refund second = refundService.requestFullRefund(merchantId, payment.getId(), "attempt-2").resource();

        assertThat(second.getId()).isNotEqualTo(first.getId());
        assertThat(second.getStatus()).isEqualTo(RefundStatus.PENDING);
    }

    private Payment succeededPayment(UUID merchantId) {
        Payment payment = Payment.createPending(merchantId, new BigDecimal("1250.00"), "TRY", "pm_test_success",
                null, NOW);
        payment.markSucceeded(NOW);
        return payments.saveAndFlush(payment);
    }

    private static org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder refund(UUID paymentId,
            String key) {
        return post("/api/v1/payments/{id}/refunds", paymentId).header("Idempotency-Key", key);
    }
}
