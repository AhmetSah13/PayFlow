package com.payflow.contracts.ledger;

import java.math.BigDecimal;
import java.util.Objects;
import java.util.UUID;

/** The payment journal exists (newly posted or already posted for this payment). */
public record LedgerPosted(UUID paymentId, UUID journalId, BigDecimal amount, BigDecimal fee, BigDecimal netAmount,
        String currency) {

    public LedgerPosted {
        Objects.requireNonNull(paymentId, "paymentId");
        Objects.requireNonNull(journalId, "journalId");
        Objects.requireNonNull(amount, "amount");
        Objects.requireNonNull(fee, "fee");
        Objects.requireNonNull(netAmount, "netAmount");
        Objects.requireNonNull(currency, "currency");
    }
}
