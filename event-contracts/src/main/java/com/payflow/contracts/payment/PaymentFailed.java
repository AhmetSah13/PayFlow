package com.payflow.contracts.payment;

import java.math.BigDecimal;
import java.util.Objects;
import java.util.UUID;

/** Final: declined by the provider ({@code PAYMENT_DECLINED}) or rejected by the ledger and compensated. */
public record PaymentFailed(UUID paymentId, BigDecimal amount, String currency, String reason) {

    public PaymentFailed {
        Objects.requireNonNull(paymentId, "paymentId");
        Objects.requireNonNull(amount, "amount");
        Objects.requireNonNull(currency, "currency");
        Objects.requireNonNull(reason, "reason");
    }
}
