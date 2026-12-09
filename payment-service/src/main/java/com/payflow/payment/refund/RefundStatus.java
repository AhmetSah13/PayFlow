package com.payflow.payment.refund;

public enum RefundStatus {
    /** Requested; awaiting the ledger reversal (Phase 3). */
    PENDING,
    SUCCEEDED,
    FAILED
}
