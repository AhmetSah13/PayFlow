package com.payflow.contracts.ledger;

import java.util.Objects;
import java.util.UUID;

/** Definitive business rejection: no journal was created for the payment. Never sent for technical errors. */
public record LedgerRejected(UUID paymentId, String reason) {

    public LedgerRejected {
        Objects.requireNonNull(paymentId, "paymentId");
        Objects.requireNonNull(reason, "reason");
    }
}
