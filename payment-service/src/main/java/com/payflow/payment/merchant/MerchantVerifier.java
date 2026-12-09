package com.payflow.payment.merchant;

import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.cloud.client.circuitbreaker.CircuitBreakerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Component;

import com.payflow.payment.error.ApiException;

import feign.FeignException;

/**
 * Resolves the caller's merchant by forwarding the caller's own verified JWT to Merchant Service.
 * The merchant identifier therefore never comes from client input.
 * <p>
 * Failure policy: any technical failure (timeout, connection error, 5xx, open circuit) yields HTTP 503.
 * There is deliberately no fallback that assumes a merchant is active.
 */
@Component
public class MerchantVerifier {

    static final String CIRCUIT_BREAKER_ID = "merchant-service";
    private static final Logger log = LoggerFactory.getLogger(MerchantVerifier.class);

    private final MerchantClient merchantClient;
    private final CircuitBreakerFactory<?, ?> circuitBreakerFactory;

    MerchantVerifier(MerchantClient merchantClient, CircuitBreakerFactory<?, ?> circuitBreakerFactory) {
        this.merchantClient = merchantClient;
        this.circuitBreakerFactory = circuitBreakerFactory;
    }

    /** Any registered merchant, including suspended ones (read access to own history). */
    public VerifiedMerchant resolve(Jwt jwt) {
        String authorization = "Bearer " + jwt.getTokenValue();
        Optional<MerchantClient.MerchantVerification> verification = circuitBreakerFactory
                .create(CIRCUIT_BREAKER_ID)
                .run(() -> lookup(authorization), failure -> {
                    log.warn("Merchant verification failed: {}", failure.toString());
                    throw unavailable();
                });
        return verification
                .filter(v -> v.merchantId() != null && v.status() != null)
                .map(v -> new VerifiedMerchant(v.merchantId(), v.status()))
                .orElseThrow(() -> new ApiException(HttpStatus.FORBIDDEN, "merchant-not-registered",
                        "Merchant not registered", "The authenticated identity is not mapped to a merchant."));
    }

    /** Merchant that may create payments or refunds. */
    public VerifiedMerchant requireActive(Jwt jwt) {
        VerifiedMerchant merchant = resolve(jwt);
        if (!merchant.isActive()) {
            throw new ApiException(HttpStatus.FORBIDDEN, "merchant-not-active", "Merchant not active",
                    "The merchant is not active and cannot perform financial operations.");
        }
        return merchant;
    }

    private Optional<MerchantClient.MerchantVerification> lookup(String authorization) {
        try {
            return Optional.ofNullable(merchantClient.currentMerchant(authorization));
        } catch (FeignException.NotFound notRegistered) {
            // A definitive business answer, not a technical failure: must not open the circuit.
            return Optional.empty();
        }
    }

    private static ApiException unavailable() {
        return new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "merchant-service-unavailable",
                "Merchant verification unavailable",
                "Merchant status could not be verified. No operation was performed; retry later.");
    }
}
