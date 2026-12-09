package com.payflow.contracts.payment;

import java.math.BigDecimal;
import java.util.Objects;
import java.util.UUID;

/** The simulated provider authorized the payment; the ledger must now record it. */
public record PaymentAuthorized(UUID paymentId, BigDecimal amount, String currency) {

    public PaymentAuthorized {
        Objects.requireNonNull(paymentId, "paymentId");
        Objects.requireNonNull(amount, "amount");
        Objects.requireNonNull(currency, "currency");
    }
}
