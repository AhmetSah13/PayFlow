package com.payflow.payment.refund;

import java.math.BigDecimal;
import java.net.URI;
import java.time.Instant;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

import com.payflow.payment.merchant.MerchantVerifier;
import com.payflow.payment.payment.CreationResult;
import com.payflow.payment.web.IdempotencyHeaders;

import io.swagger.v3.oas.annotations.Operation;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

@RestController
class RefundController {

    private final RefundService refundService;
    private final MerchantVerifier merchantVerifier;

    RefundController(RefundService refundService, MerchantVerifier merchantVerifier) {
        this.refundService = refundService;
        this.merchantVerifier = merchantVerifier;
    }

    @Operation(summary = "Request a full refund",
            description = "Only SUCCEEDED payments are refundable. Returns 202 with a PENDING refund; the final "
                    + "state depends on the ledger reversal (Phase 3).")
    @PostMapping("/api/v1/payments/{paymentId}/refunds")
    ResponseEntity<RefundResponse> create(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID paymentId,
            @RequestHeader(IdempotencyHeaders.KEY) @NotBlank @Size(max = 100)
            @Pattern(regexp = IdempotencyHeaders.KEY_PATTERN) String idempotencyKey) {
        UUID merchantId = merchantVerifier.requireActive(jwt).id();
        CreationResult<Refund> result = refundService.requestFullRefund(merchantId, paymentId, idempotencyKey);
        return ResponseEntity.status(HttpStatus.ACCEPTED)
                .location(URI.create("/api/v1/refunds/" + result.resource().getId()))
                .header(IdempotencyHeaders.REPLAYED, String.valueOf(result.replayed()))
                .body(RefundResponse.from(result.resource()));
    }

    @GetMapping("/api/v1/refunds/{id}")
    RefundResponse get(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id) {
        return RefundResponse.from(refundService.get(merchantVerifier.resolve(jwt).id(), id));
    }

    record RefundResponse(UUID id, UUID paymentId, UUID merchantId, BigDecimal amount, String currency,
            RefundStatus status, String failureReason, Instant createdAt, Instant updatedAt) {

        static RefundResponse from(Refund refund) {
            return new RefundResponse(refund.getId(), refund.getPaymentId(), refund.getMerchantId(),
                    refund.getAmount(), refund.getCurrency(), refund.getStatus(), refund.getFailureReason(),
                    refund.getCreatedAt(), refund.getUpdatedAt());
        }
    }
}
