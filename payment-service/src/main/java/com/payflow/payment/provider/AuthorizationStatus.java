package com.payflow.payment.provider;

public enum AuthorizationStatus {
    AUTHORIZED,
    DECLINED,
    /** Released by a compensating action (Phase 3 saga). */
    VOIDED
}
