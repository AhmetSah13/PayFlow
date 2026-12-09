package com.payflow.merchant.merchant;

import org.springframework.http.HttpStatus;

import com.payflow.merchant.error.ApiException;

final class MerchantErrors {

    private MerchantErrors() {
    }

    static ApiException notFound() {
        return new ApiException(HttpStatus.NOT_FOUND, "merchant-not-found", "Merchant not found",
                "No merchant exists with the given identifier.");
    }

    static ApiException notRegistered() {
        return new ApiException(HttpStatus.NOT_FOUND, "merchant-not-registered", "Merchant not registered",
                "The authenticated identity is not mapped to a merchant.");
    }

    static ApiException subjectAlreadyMapped() {
        return new ApiException(HttpStatus.CONFLICT, "merchant-subject-already-mapped", "Identity already mapped",
                "The identity is already mapped to a merchant.");
    }
}
