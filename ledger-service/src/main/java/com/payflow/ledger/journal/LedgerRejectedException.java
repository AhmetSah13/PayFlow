package com.payflow.ledger.journal;

/**
 * Definitive business rejection of a ledger operation (never a technical failure).
 * In Phase 3 this becomes a LedgerRejected / RefundLedgerRejected event.
 */
public class LedgerRejectedException extends RuntimeException {

    private final String reason;

    public LedgerRejectedException(String reason, String message) {
        super(message);
        this.reason = reason;
    }

    public String reason() {
        return reason;
    }
}
