package com.payflow.payment.payment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import com.payflow.payment.idempotency.IdempotencyService;

class PaymentDomainTest {

    private static final Instant NOW = Instant.parse("2026-12-08T10:00:00Z");

    @Test
    void newPaymentIsPendingWithAmountNormalisedToTwoDecimals() {
        Payment payment = pending(new BigDecimal("1250"));

        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.PENDING);
        assertThat(payment.getAmount()).isEqualByComparingTo("1250.00");
        assertThat(payment.getAmount().scale()).isEqualTo(2);
    }

    @Test
    void neverRoundsClientAmounts() {
        assertThatThrownBy(() -> pending(new BigDecimal("10.005"))).isInstanceOf(ArithmeticException.class);
    }

    @Test
    void rejectsNonPositiveAmountAndForeignCurrency() {
        assertThatThrownBy(() -> pending(BigDecimal.ZERO)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Payment.createPending(UUID.randomUUID(), BigDecimal.TEN, "USD", "pm_test_success",
                null, NOW)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void pendingMayBecomeSucceededOrFailedOnly() {
        Payment succeeded = pending(BigDecimal.TEN);
        succeeded.markSucceeded(NOW);
        assertThat(succeeded.getStatus()).isEqualTo(PaymentStatus.SUCCEEDED);

        Payment failed = pending(BigDecimal.TEN);
        failed.markFailed("PAYMENT_DECLINED", NOW);
        assertThat(failed.getStatus()).isEqualTo(PaymentStatus.FAILED);
        assertThat(failed.getFailureReason()).isEqualTo("PAYMENT_DECLINED");
    }

    @Test
    void terminalStatesCannotChange() {
        Payment succeeded = pending(BigDecimal.TEN);
        succeeded.markSucceeded(NOW);
        assertThatThrownBy(() -> succeeded.markFailed("X", NOW)).isInstanceOf(IllegalStateException.class);

        Payment failed = pending(BigDecimal.TEN);
        failed.markFailed("X", NOW);
        assertThatThrownBy(() -> failed.markSucceeded(NOW)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void fingerprintIgnoresAmountFormattingButNotContent() {
        String a = IdempotencyService.fingerprint(
                new CreatePaymentCommand(new BigDecimal("1250"), "TRY", "pm_test_success", null).canonicalForm());
        String b = IdempotencyService.fingerprint(
                new CreatePaymentCommand(new BigDecimal("1250.00"), "TRY", "pm_test_success", null).canonicalForm());
        String c = IdempotencyService.fingerprint(
                new CreatePaymentCommand(new BigDecimal("1250.01"), "TRY", "pm_test_success", null).canonicalForm());

        assertThat(a).isEqualTo(b).hasSize(64);
        assertThat(c).isNotEqualTo(a);
    }

    private static Payment pending(BigDecimal amount) {
        return Payment.createPending(UUID.randomUUID(), amount, "TRY", "pm_test_success", null, NOW);
    }
}
