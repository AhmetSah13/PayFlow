package com.payflow.payment.provider;

import java.math.BigDecimal;
import java.time.Clock;
import java.util.UUID;

import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Deterministic in-process stand-in for a card processor. No real card data is accepted:
 * the outcome depends only on the test token.
 */
@Component
public class SimulatedPaymentProvider {

    public static final String TOKEN_SUCCESS = "pm_test_success";
    public static final String TOKEN_DECLINED = "pm_test_declined";
    /** Regex used by request validation; must list exactly the tokens handled below. */
    public static final String SUPPORTED_TOKENS_PATTERN = "^(pm_test_success|pm_test_declined)$";
    static final String DECLINE_CODE = "card_declined";

    private final SimulatedAuthorizationRepository authorizations;
    private final Clock clock;

    SimulatedPaymentProvider(SimulatedAuthorizationRepository authorizations, Clock clock) {
        this.authorizations = authorizations;
        this.clock = clock;
    }

    /** Authorizes a payment once; repeated calls return the original outcome. */
    @Transactional(propagation = Propagation.MANDATORY)
    public SimulatedAuthorization authorize(UUID paymentId, BigDecimal amount, String currency, String token) {
        return authorizations.findByPaymentId(paymentId).orElseGet(() -> {
            AuthorizationStatus status = switch (token) {
                case TOKEN_SUCCESS -> AuthorizationStatus.AUTHORIZED;
                case TOKEN_DECLINED -> AuthorizationStatus.DECLINED;
                default -> throw new IllegalArgumentException("Unsupported simulated payment token");
            };
            String declineCode = status == AuthorizationStatus.DECLINED ? DECLINE_CODE : null;
            return authorizations.save(
                    SimulatedAuthorization.of(paymentId, amount, currency, status, declineCode, clock.instant()));
        });
    }

    /** Compensating action for the Phase 3 saga. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void voidAuthorization(UUID paymentId) {
        authorizations.findByPaymentId(paymentId)
                .orElseThrow(() -> new IllegalStateException("No authorization for payment " + paymentId))
                .voidAuthorization(clock.instant());
    }
}
