package com.payflow.payment.payment;

import java.net.URI;
import java.util.UUID;

import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.payflow.payment.merchant.MerchantVerifier;
import com.payflow.payment.payment.PaymentDtos.CreatePaymentRequest;
import com.payflow.payment.payment.PaymentDtos.PaymentResponse;
import com.payflow.payment.web.IdempotencyHeaders;
import com.payflow.payment.web.PageResponse;

import io.swagger.v3.oas.annotations.Operation;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

@RestController
@RequestMapping("/api/v1/payments")
class PaymentController {

    private final PaymentService paymentService;
    private final MerchantVerifier merchantVerifier;

    PaymentController(PaymentService paymentService, MerchantVerifier merchantVerifier) {
        this.paymentService = paymentService;
        this.merchantVerifier = merchantVerifier;
    }

    @Operation(summary = "Create a simulated payment",
            description = "Returns 202 with the current status. Authorized payments stay PENDING until the "
                    + "ledger confirms them (Phase 3); declined payments are FAILED.")
    @PostMapping
    ResponseEntity<PaymentResponse> create(@AuthenticationPrincipal Jwt jwt,
            @RequestHeader(IdempotencyHeaders.KEY) @NotBlank @Size(max = 100)
            @Pattern(regexp = IdempotencyHeaders.KEY_PATTERN) String idempotencyKey,
            @Valid @RequestBody CreatePaymentRequest request) {
        UUID merchantId = merchantVerifier.requireActive(jwt).id();
        CreationResult<Payment> result = paymentService.create(merchantId, idempotencyKey, request.toCommand());
        return ResponseEntity.status(HttpStatus.ACCEPTED)
                .location(URI.create("/api/v1/payments/" + result.resource().getId()))
                .header(IdempotencyHeaders.REPLAYED, String.valueOf(result.replayed()))
                .body(PaymentResponse.from(result.resource()));
    }

    @GetMapping("/{id}")
    PaymentResponse get(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id) {
        return PaymentResponse.from(paymentService.get(merchantVerifier.resolve(jwt).id(), id));
    }

    @GetMapping
    PageResponse<PaymentResponse> list(@AuthenticationPrincipal Jwt jwt,
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        UUID merchantId = merchantVerifier.resolve(jwt).id();
        PageRequest pageRequest = PageRequest.of(page, size, Sort.by(Sort.Direction.DESC, "createdAt"));
        return PageResponse.from(paymentService.list(merchantId, pageRequest), PaymentResponse::from);
    }
}
