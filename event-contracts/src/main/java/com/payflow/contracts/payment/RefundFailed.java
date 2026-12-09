package com.payflow.contracts.payment;

import java.math.BigDecimal;
import java.util.Objects;
import java.util.UUID;

/** Final: the ledger definitively rejected the reversal. */
public record RefundFailed(UUID refundId, UUID paymentId, BigDecimal amount, String currency, String reason) {

    public RefundFailed {
        Objects.requireNonNull(refundId, "refundId");
        Objects.requireNonNull(paymentId, "paymentId");
        Objects.requireNonNull(amount, "amount");
        Objects.requireNonNull(currency, "currency");
        Objects.requireNonNull(reason, "reason");
    }
}
