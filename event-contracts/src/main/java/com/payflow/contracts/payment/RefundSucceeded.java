package com.payflow.contracts.payment;

import java.math.BigDecimal;
import java.util.Objects;
import java.util.UUID;

/** Final: the ledger reversal was recorded. */
public record RefundSucceeded(UUID refundId, UUID paymentId, BigDecimal amount, String currency) {

    public RefundSucceeded {
        Objects.requireNonNull(refundId, "refundId");
        Objects.requireNonNull(paymentId, "paymentId");
        Objects.requireNonNull(amount, "amount");
        Objects.requireNonNull(currency, "currency");
    }
}
