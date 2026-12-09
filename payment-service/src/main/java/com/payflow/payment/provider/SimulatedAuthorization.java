package com.payflow.payment.provider;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

@Entity
@Table(name = "simulated_authorizations")
public class SimulatedAuthorization {

    @Id
    private UUID id;

    @Column(name = "payment_id", nullable = false, updatable = false)
    private UUID paymentId;

    @Column(nullable = false, precision = 19, scale = 2, updatable = false)
    private BigDecimal amount;

    @Column(nullable = false, length = 3, updatable = false)
    private String currency;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private AuthorizationStatus status;

    @Column(name = "decline_code", length = 64, updatable = false)
    private String declineCode;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Version
    private Long version;

    protected SimulatedAuthorization() {
    }

    static SimulatedAuthorization of(UUID paymentId, BigDecimal amount, String currency, AuthorizationStatus status,
            String declineCode, Instant now) {
        SimulatedAuthorization authorization = new SimulatedAuthorization();
        authorization.id = UUID.randomUUID();
        authorization.paymentId = paymentId;
        authorization.amount = amount;
        authorization.currency = currency;
        authorization.status = status;
        authorization.declineCode = declineCode;
        authorization.createdAt = now;
        authorization.updatedAt = now;
        return authorization;
    }

    /** Compensation: release an authorization that will not be captured. Idempotent. */
    void voidAuthorization(Instant now) {
        if (status == AuthorizationStatus.VOIDED) {
            return;
        }
        if (status != AuthorizationStatus.AUTHORIZED) {
            throw new IllegalStateException("Only AUTHORIZED authorizations can be voided, was " + status);
        }
        status = AuthorizationStatus.VOIDED;
        updatedAt = now;
    }

    public UUID getId() {
        return id;
    }

    public UUID getPaymentId() {
        return paymentId;
    }

    public AuthorizationStatus getStatus() {
        return status;
    }

    public String getDeclineCode() {
        return declineCode;
    }
}
