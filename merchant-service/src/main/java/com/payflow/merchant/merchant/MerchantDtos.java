package com.payflow.merchant.merchant;

import java.time.Instant;
import java.util.UUID;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

final class MerchantDtos {

    private MerchantDtos() {
    }

    record CreateMerchantRequest(
            @NotBlank @Size(max = 100) String name,
            /* Keycloak user ids are UUIDs. */
            @NotBlank @Pattern(regexp = "^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$",
                    message = "must be a Keycloak user id (UUID)") String keycloakSubject) {
    }

    record UpdateMerchantStatusRequest(@NotNull MerchantStatus status) {
    }

    record MerchantResponse(UUID id, String name, String keycloakSubject, MerchantStatus status,
            Instant createdAt, Instant updatedAt) {

        static MerchantResponse from(Merchant merchant) {
            return new MerchantResponse(merchant.getId(), merchant.getName(), merchant.getKeycloakSubject(),
                    merchant.getStatus(), merchant.getCreatedAt(), merchant.getUpdatedAt());
        }
    }

    /** Minimal answer for internal callers: who the caller's merchant is and whether it may transact. */
    record MerchantVerificationResponse(UUID merchantId, MerchantStatus status) {
    }
}
