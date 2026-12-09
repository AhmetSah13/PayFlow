package com.payflow.payment.payment;

public enum PaymentStatus {
    /** Created; authorized or awaiting the ledger confirmation that completes it (Phase 3). */
    PENDING,
    /** Authorized and recorded by the ledger. Only set by the Phase 3 saga. */
    SUCCEEDED,
    FAILED
}
