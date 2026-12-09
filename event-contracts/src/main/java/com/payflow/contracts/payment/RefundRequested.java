package com.payflow.contracts.payment;

import java.math.BigDecimal;
import java.util.Objects;
import java.util.UUID;

/** A full refund was requested; the ledger must reverse the original payment journal. */
public record RefundRequested(UUID refundId, UUID paymentId, BigDecimal amount, String currency) {

    public RefundRequested {
        Objects.requireNonNull(refundId, "refundId");
        Objects.requireNonNull(paymentId, "paymentId");
        Objects.requireNonNull(amount, "amount");
        Objects.requireNonNull(currency, "currency");
    }
}
