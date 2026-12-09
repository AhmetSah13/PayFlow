package com.payflow.payment.web;

public final class IdempotencyHeaders {

    public static final String KEY = "Idempotency-Key";
    /** Response header telling the client whether an earlier identical request was returned. */
    public static final String REPLAYED = "Idempotent-Replayed";
    public static final String KEY_PATTERN = "^[A-Za-z0-9._:-]+$";

    private IdempotencyHeaders() {
    }
}
