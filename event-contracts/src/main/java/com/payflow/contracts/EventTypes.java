package com.payflow.contracts;

/** Event type names (the {@code eventType} envelope field). All are currently at schema version 1. */
public final class EventTypes {

    public static final int SCHEMA_VERSION = 1;

    // Published by Payment Service on Topics.PAYMENT_EVENTS
    public static final String PAYMENT_AUTHORIZED = "PaymentAuthorized";
    public static final String PAYMENT_SUCCEEDED = "PaymentSucceeded";
    public static final String PAYMENT_FAILED = "PaymentFailed";
    public static final String REFUND_REQUESTED = "RefundRequested";
    public static final String REFUND_SUCCEEDED = "RefundSucceeded";
    public static final String REFUND_FAILED = "RefundFailed";

    // Published by Ledger Service on Topics.LEDGER_EVENTS
    public static final String LEDGER_POSTED = "LedgerPosted";
    public static final String LEDGER_REJECTED = "LedgerRejected";
    public static final String REFUND_LEDGER_POSTED = "RefundLedgerPosted";
    public static final String REFUND_LEDGER_REJECTED = "RefundLedgerRejected";

    private EventTypes() {
    }
}
