package com.payflow.payment.payment;

import java.math.BigDecimal;

/** Validated payment request. The canonical form drives the idempotency fingerprint. */
public record CreatePaymentCommand(BigDecimal amount, String currency, String paymentMethod, String description) {

    String canonicalForm() {
        return String.join("|",
                "amount=" + MoneyRules.normalize(amount).toPlainString(),
                "currency=" + currency,
                "paymentMethod=" + paymentMethod,
                "description=" + (description == null ? "" : description));
    }
}
