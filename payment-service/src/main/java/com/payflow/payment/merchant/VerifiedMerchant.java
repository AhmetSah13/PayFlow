package com.payflow.payment.merchant;

import java.util.UUID;

/** Merchant identity confirmed by Merchant Service for the current caller. */
public record VerifiedMerchant(UUID id, String status) {

    public boolean isActive() {
        return "ACTIVE".equals(status);
    }
}
