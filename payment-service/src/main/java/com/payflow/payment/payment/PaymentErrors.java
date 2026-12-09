package com.payflow.payment.payment;

import org.springframework.http.HttpStatus;

import com.payflow.payment.error.ApiException;

public final class PaymentErrors {

    private PaymentErrors() {
    }

    /** Also used for other merchants' payments, so their existence is not revealed. */
    public static ApiException notFound() {
        return new ApiException(HttpStatus.NOT_FOUND, "payment-not-found", "Payment not found",
                "No payment with this identifier exists for the authenticated merchant.");
    }
}
