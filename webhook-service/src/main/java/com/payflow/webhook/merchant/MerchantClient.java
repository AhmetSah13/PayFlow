package com.payflow.webhook.merchant;

import java.util.UUID;

import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.http.HttpHeaders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;

/** Resolved through Eureka + Spring Cloud LoadBalancer ({@code lb://merchant-service}). */
@FeignClient(name = "merchant-service", path = "/internal/v1/merchants")
interface MerchantClient {

    @GetMapping("/current")
    MerchantVerification currentMerchant(@RequestHeader(HttpHeaders.AUTHORIZATION) String authorization);

    record MerchantVerification(UUID merchantId, String status) {
    }
}
