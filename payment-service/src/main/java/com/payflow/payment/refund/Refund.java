package com.payflow.payment.refund;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

import com.payflow.payment.payment.Payment;
import com.payflow.payment.payment.PaymentStatus;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

/** Full refund of a payment. Transitions: PENDING -> SUCCEEDED and PENDING -> FAILED. */
@Entity
@Table(name = "refunds")
public class Refund {

    @Id
    private UUID id;

    @Column(name = "payment_id", nullable = false, updatable = false)
    private UUID paymentId;

    @Column(name = "merchant_id", nullable = false, updatable = false)
    private UUID merchantId;

    @Column(nullable = false, precision = 19, scale = 2, updatable = false)
    private BigDecimal amount;

    @Column(nullable = false, length = 3, updatable = false)
    private String currency;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private RefundStatus status;

    @Column(name = "failure_reason", length = 64)
    private String failureReason;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Version
    private Long version;

    protected Refund() {
    }

    /** Full refund: the amount is always the original payment amount (partial refunds are out of scope). */
    static Refund requestFull(Payment payment, Instant now) {
        if (payment.getStatus() != PaymentStatus.SUCCEEDED) {
            throw new IllegalStateException("Only SUCCEEDED payments can be refunded");
        }
        Refund refund = new Refund();
        refund.id = UUID.randomUUID();
        refund.paymentId = payment.getId();
        refund.merchantId = payment.getMerchantId();
        refund.amount = payment.getAmount();
        refund.currency = payment.getCurrency();
        refund.status = RefundStatus.PENDING;
        refund.createdAt = now;
        refund.updatedAt = now;
        return refund;
    }

    /** Ledger reversal confirmed. Invoked by the Phase 3 saga only. */
    public void markSucceeded(Instant now) {
        requirePending(RefundStatus.SUCCEEDED);
        status = RefundStatus.SUCCEEDED;
        updatedAt = now;
    }

    public void markFailed(String reason, Instant now) {
        requirePending(RefundStatus.FAILED);
        status = RefundStatus.FAILED;
        failureReason = Objects.requireNonNull(reason);
        updatedAt = now;
    }

    private void requirePending(RefundStatus target) {
        if (status != RefundStatus.PENDING) {
            throw new IllegalStateException("Illegal refund transition " + status + " -> " + target);
        }
    }

    public UUID getId() {
        return id;
    }

    public UUID getPaymentId() {
        return paymentId;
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

    public RefundStatus getStatus() {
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
