package com.payflow.webhook.delivery;

public enum DeliveryStatus {
    /** Waiting for the first attempt or a retry. */
    PENDING,
    /** The destination answered 2xx. */
    SUCCEEDED,
    /** All attempts failed; no further automatic retries. */
    FAILED
}
