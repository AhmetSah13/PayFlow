package com.payflow.payment.payment;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Pageable;

import com.payflow.payment.support.Concurrently;
import com.payflow.payment.support.Concurrently.Outcome;
import com.payflow.payment.support.IntegrationTestBase;

class PaymentConcurrencyIntegrationTest extends IntegrationTestBase {

    private static final int THREADS = 10;

    @Autowired
    private PaymentService paymentService;
    @Autowired
    private PaymentRepository payments;

    @Test
    void concurrentIdenticalRequestsCreateExactlyOnePayment() throws Exception {
        UUID merchantId = UUID.randomUUID();
        CreatePaymentCommand command = new CreatePaymentCommand(new BigDecimal("750.00"), "TRY", "pm_test_success", null);

        List<Outcome<CreationResult<Payment>>> outcomes = Concurrently.run(THREADS,
                i -> () -> paymentService.create(merchantId, "same-key", command));

        assertThat(outcomes).allSatisfy(outcome -> assertThat(outcome.error()).isNull());
        assertThat(outcomes).extracting(o -> o.result().resource().getId()).containsOnly(
                outcomes.getFirst().result().resource().getId());
        assertThat(outcomes).filteredOn(o -> !o.result().replayed()).hasSize(1);
        assertThat(payments.findByMerchantId(merchantId, Pageable.unpaged()).getTotalElements()).isEqualTo(1);
    }
}
