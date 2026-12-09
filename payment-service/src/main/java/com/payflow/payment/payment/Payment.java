package com.payflow.payment.payment;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

/**
 * Payment aggregate. Allowed transitions: PENDING -> SUCCEEDED and PENDING -> FAILED.
 * SUCCEEDED and FAILED are terminal.
 */
@Entity
@Table(name = "payments")
public class Payment {

    @Id
    private UUID id;

    @Column(name = "merchant_id", nullable = false, updatable = false)
    private UUID merchantId;

    @Column(nullable = false, precision = 19, scale = 2, updatable = false)
    private BigDecimal amount;

    @Column(nullable = false, length = 3, updatable = false)
    private String currency;

    @Column(name = "payment_method", nullable = false, length = 32, updatable = false)
    private String paymentMethod;

    @Column(length = 255, updatable = false)
    private String description;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private PaymentStatus status;

    @Column(name = "failure_reason", length = 64)
    private String failureReason;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Version
    private Long version;

    protected Payment() {
    }

    public static Payment createPending(UUID merchantId, BigDecimal amount, String currency, String paymentMethod,
            String description, Instant now) {
        Payment payment = new Payment();
        payment.id = UUID.randomUUID();
        payment.merchantId = Objects.requireNonNull(merchantId);
        payment.amount = MoneyRules.normalize(amount);
        if (payment.amount.signum() <= 0) {
            throw new IllegalArgumentException("Payment amount must be positive");
        }
        if (!MoneyRules.CURRENCY.equals(currency)) {
            throw new IllegalArgumentException("Unsupported currency: " + currency);
        }
        payment.currency = currency;
        payment.paymentMethod = Objects.requireNonNull(paymentMethod);
        payment.description = description;
        payment.status = PaymentStatus.PENDING;
        payment.createdAt = now;
        payment.updatedAt = now;
        return payment;
    }

    /** Ledger confirmed the financial records. Invoked by the Phase 3 saga only. */
    public void markSucceeded(Instant now) {
        requirePending(PaymentStatus.SUCCEEDED);
        status = PaymentStatus.SUCCEEDED;
        updatedAt = now;
    }

    public void markFailed(String reason, Instant now) {
        requirePending(PaymentStatus.FAILED);
        status = PaymentStatus.FAILED;
        failureReason = Objects.requireNonNull(reason);
        updatedAt = now;
    }

    private void requirePending(PaymentStatus target) {
        if (status != PaymentStatus.PENDING) {
            throw new IllegalStateException("Illegal payment transition " + status + " -> " + target);
        }
    }

    public UUID getId() {
        return id;
    }

    public UUID getMerchantId() {
        return merchantId;
    }

    public BigDecimal getAmount() {
        return amount;
    }

    public String getCurrency() {
        return currency;
    }

    public String getPaymentMethod() {
        return paymentMethod;
    }

    public String getDescription() {
        return description;
    }

    public PaymentStatus getStatus() {
        return status;
    }

    public String getFailureReason() {
        return failureReason;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }
}
