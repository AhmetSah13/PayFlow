package com.payflow.merchant.merchant;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

import com.payflow.merchant.merchant.MerchantDtos.MerchantVerificationResponse;

import io.swagger.v3.oas.annotations.Hidden;

/**
 * Service-to-service endpoint. Callers forward the end user's verified JWT; the merchant is resolved
 * from that token's subject, so the endpoint only ever reveals the caller's own merchant.
 * Not routed by the API gateway.
 */
@Hidden
@RestController
@RequestMapping("/internal/v1/merchants")
class InternalMerchantController {

    private final MerchantService merchantService;

    InternalMerchantController(MerchantService merchantService) {
        this.merchantService = merchantService;
    }

    @GetMapping("/current")
    MerchantVerificationResponse current(JwtAuthenticationToken authentication) {
        Merchant merchant = merchantService.findBySubject(authentication.getName());
        return new MerchantVerificationResponse(merchant.getId(), merchant.getStatus());
    }
}
