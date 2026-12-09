package com.payflow.contracts.ledger;

import java.util.Objects;
import java.util.UUID;

/** Definitive business rejection of a refund reversal: no reversal journal was created. */
public record RefundLedgerRejected(UUID refundId, UUID paymentId, String reason) {

    public RefundLedgerRejected {
        Objects.requireNonNull(refundId, "refundId");
        Objects.requireNonNull(paymentId, "paymentId");
        Objects.requireNonNull(reason, "reason");
    }
}
