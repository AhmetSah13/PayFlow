package com.payflow.payment.refund;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import com.payflow.payment.payment.Payment;

class RefundDomainTest {

    private static final Instant NOW = Instant.parse("2026-12-08T10:00:00Z");

    @Test
    void fullRefundCopiesPaymentAmountAndStartsPending() {
        Payment payment = payment();
        payment.markSucceeded(NOW);

        Refund refund = Refund.requestFull(payment, NOW);

        assertThat(refund.getStatus()).isEqualTo(RefundStatus.PENDING);
        assertThat(refund.getAmount()).isEqualByComparingTo(payment.getAmount());
        assertThat(refund.getPaymentId()).isEqualTo(payment.getId());
        assertThat(refund.getMerchantId()).isEqualTo(payment.getMerchantId());
    }

    @Test
    void onlySucceededPaymentsAreRefundable() {
        Payment pending = payment();
        assertThatThrownBy(() -> Refund.requestFull(pending, NOW)).isInstanceOf(IllegalStateException.class);

        Payment failed = payment();
        failed.markFailed("PAYMENT_DECLINED", NOW);
        assertThatThrownBy(() -> Refund.requestFull(failed, NOW)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void refundTransitionsAreOneWay() {
        Payment payment = payment();
        payment.markSucceeded(NOW);
        Refund refund = Refund.requestFull(payment, NOW);
        refund.markSucceeded(NOW);

        assertThatThrownBy(() -> refund.markFailed("X", NOW)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> refund.markSucceeded(NOW)).isInstanceOf(IllegalStateException.class);
    }

    private static Payment payment() {
        return Payment.createPending(UUID.randomUUID(), new BigDecimal("1250.00"), "TRY", "pm_test_success", null, NOW);
    }
}
