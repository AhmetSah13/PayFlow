package com.payflow.contracts.payment;

import java.math.BigDecimal;
import java.util.Objects;
import java.util.UUID;

/** Final: authorized and recorded by the ledger. */
public record PaymentSucceeded(UUID paymentId, BigDecimal amount, String currency) {

    public PaymentSucceeded {
        Objects.requireNonNull(paymentId, "paymentId");
        Objects.requireNonNull(amount, "amount");
        Objects.requireNonNull(currency, "currency");
    }
}
