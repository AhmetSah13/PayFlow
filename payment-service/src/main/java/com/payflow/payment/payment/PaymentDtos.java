package com.payflow.payment.payment;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import com.payflow.payment.provider.SimulatedPaymentProvider;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public final class PaymentDtos {

    private PaymentDtos() {
    }

    public record CreatePaymentRequest(
            @NotNull @DecimalMin(MoneyRules.MIN_AMOUNT) @DecimalMax(MoneyRules.MAX_AMOUNT)
            @Digits(integer = MoneyRules.MAX_INTEGER_DIGITS, fraction = MoneyRules.SCALE) BigDecimal amount,
            @NotNull @Pattern(regexp = "^" + MoneyRules.CURRENCY + "$", message = "only TRY is supported") String currency,
            @NotNull @Pattern(regexp = SimulatedPaymentProvider.SUPPORTED_TOKENS_PATTERN,
                    message = "must be a simulated test token (pm_test_success or pm_test_declined)") String paymentMethod,
            @Size(max = 255) String description) {

        public CreatePaymentCommand toCommand() {
            return new CreatePaymentCommand(amount, currency, paymentMethod, description);
        }
    }

    public record PaymentResponse(UUID id, UUID merchantId, BigDecimal amount, String currency, String paymentMethod,
            String description, PaymentStatus status, String failureReason, Instant createdAt, Instant updatedAt) {

        public static PaymentResponse from(Payment payment) {
            return new PaymentResponse(payment.getId(), payment.getMerchantId(), payment.getAmount(),
                    payment.getCurrency(), payment.getPaymentMethod(), payment.getDescription(), payment.getStatus(),
                    payment.getFailureReason(), payment.getCreatedAt(), payment.getUpdatedAt());
        }
    }
}
