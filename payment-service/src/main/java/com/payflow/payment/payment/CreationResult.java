package com.payflow.payment.payment;

/** Result of an idempotent create: {@code replayed} is true when an earlier identical request is returned. */
public record CreationResult<T>(T resource, boolean replayed) {
}
