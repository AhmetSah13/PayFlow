package com.payflow.webhook.merchant;

import java.util.UUID;

/** Merchant identity confirmed by Merchant Service for the current caller. */
public record VerifiedMerchant(UUID id, String status) {
}
