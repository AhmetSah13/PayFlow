package com.payflow.merchant.merchant;

import java.net.URI;
import java.util.UUID;

import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.http.ResponseEntity;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.payflow.merchant.merchant.MerchantDtos.CreateMerchantRequest;
import com.payflow.merchant.merchant.MerchantDtos.MerchantResponse;
import com.payflow.merchant.merchant.MerchantDtos.UpdateMerchantStatusRequest;
import com.payflow.merchant.web.PageResponse;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;

/** Public merchant API. Role rules are declared centrally in {@code SecurityConfig}. */
@RestController
@RequestMapping("/api/v1/merchants")
class MerchantController {

    private final MerchantService merchantService;

    MerchantController(MerchantService merchantService) {
        this.merchantService = merchantService;
    }

    /** ADMIN: create a merchant for an existing Keycloak identity. */
    @PostMapping
    ResponseEntity<MerchantResponse> create(@Valid @RequestBody CreateMerchantRequest request) {
        Merchant merchant = merchantService.create(request.name(), request.keycloakSubject());
        return ResponseEntity.created(URI.create("/api/v1/merchants/" + merchant.getId()))
                .body(MerchantResponse.from(merchant));
    }

    /** ADMIN: list merchants, newest first. */
    @GetMapping
    PageResponse<MerchantResponse> list(@RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        PageRequest pageRequest = PageRequest.of(page, size, Sort.by(Sort.Direction.DESC, "createdAt"));
        return PageResponse.from(merchantService.list(pageRequest), MerchantResponse::from);
    }

    /** MERCHANT: own profile, resolved from the token subject (never from client input). */
    @GetMapping("/me")
    MerchantResponse me(JwtAuthenticationToken authentication) {
        return MerchantResponse.from(merchantService.findBySubject(authentication.getName()));
    }

    /** ADMIN: activate or suspend a merchant. */
    @PatchMapping("/{id}/status")
    MerchantResponse changeStatus(@PathVariable UUID id, @Valid @RequestBody UpdateMerchantStatusRequest request) {
        return MerchantResponse.from(merchantService.changeStatus(id, request.status()));
    }
}
