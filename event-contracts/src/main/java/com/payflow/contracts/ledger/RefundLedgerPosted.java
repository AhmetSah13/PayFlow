package com.payflow.contracts.ledger;

import java.math.BigDecimal;
import java.util.Objects;
import java.util.UUID;

/** The reversal journal for the refund exists. */
public record RefundLedgerPosted(UUID refundId, UUID paymentId, UUID journalId, BigDecimal amount, String currency) {

    public RefundLedgerPosted {
        Objects.requireNonNull(refundId, "refundId");
        Objects.requireNonNull(paymentId, "paymentId");
        Objects.requireNonNull(journalId, "journalId");
        Objects.requireNonNull(amount, "amount");
        Objects.requireNonNull(currency, "currency");
    }
}
