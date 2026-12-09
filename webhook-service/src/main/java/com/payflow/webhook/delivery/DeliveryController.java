package com.payflow.webhook.delivery;

import java.time.Instant;
import java.util.UUID;

import org.springframework.data.domain.PageRequest;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.payflow.webhook.merchant.MerchantVerifier;
import com.payflow.webhook.web.PageResponse;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;

/** Read-only delivery history of the caller's own merchant. There is no management or replay endpoint. */
@RestController
class DeliveryController {

    private final WebhookDeliveryRepository deliveries;
    private final MerchantVerifier merchantVerifier;

    DeliveryController(WebhookDeliveryRepository deliveries, MerchantVerifier merchantVerifier) {
        this.deliveries = deliveries;
        this.merchantVerifier = merchantVerifier;
    }

    @GetMapping("/api/v1/webhooks/deliveries")
    PageResponse<DeliveryResponse> list(@AuthenticationPrincipal Jwt jwt,
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        UUID merchantId = merchantVerifier.resolve(jwt).id();
        return PageResponse.from(deliveries.findByMerchantIdOrderByCreatedAtDesc(merchantId, PageRequest.of(page, size)),
                DeliveryResponse::from);
    }

    record DeliveryResponse(UUID id, UUID eventId, String eventType, String destination, DeliveryStatus status,
            int attemptCount, Integer lastResponseStatus, String lastError, Instant nextAttemptAt,
            Instant lastAttemptAt, Instant deliveredAt, Instant createdAt) {

        static DeliveryResponse from(WebhookDelivery delivery) {
            return new DeliveryResponse(delivery.getId(), delivery.getEventId(), delivery.getEventType(),
                    delivery.getDestination(), delivery.getStatus(), delivery.getAttemptCount(),
                    delivery.getLastResponseStatus(), delivery.getLastError(), delivery.getNextAttemptAt(),
                    delivery.getLastAttemptAt(), delivery.getDeliveredAt(), delivery.getCreatedAt());
        }
    }
}
