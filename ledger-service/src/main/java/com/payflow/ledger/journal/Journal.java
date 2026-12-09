package com.payflow.ledger.journal;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

import org.hibernate.annotations.Immutable;
import org.springframework.data.domain.Persistable;

import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.OneToMany;
import jakarta.persistence.OrderBy;
import jakarta.persistence.PostLoad;
import jakarta.persistence.PostPersist;
import jakarta.persistence.Table;
import jakarta.persistence.Transient;

/**
 * Balanced, immutable journal. Construction fails unless total debits equal total credits.
 * Corrections are never edits: a refund creates a separate reversal journal.
 */
@Entity
@Immutable
@Table(name = "journals")
public class Journal implements Persistable<UUID> {

    @Id
    private UUID id;

    @Column(name = "business_reference", nullable = false, length = 100)
    private String businessReference;

    @Enumerated(EnumType.STRING)
    @Column(name = "journal_type", nullable = false, length = 32)
    private JournalType type;

    @Column(name = "merchant_id", nullable = false)
    private UUID merchantId;

    @Column(name = "payment_id", nullable = false)
    private UUID paymentId;

    @Column(name = "refund_id")
    private UUID refundId;

    @Column(name = "reversed_journal_id")
    private UUID reversedJournalId;

    @Column(nullable = false, length = 3)
    private String currency;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @OneToMany(mappedBy = "journal", cascade = CascadeType.PERSIST)
    @OrderBy("id")
    private List<JournalEntry> entries = new ArrayList<>();

    @Transient
    private boolean isNew;

    protected Journal() {
    }

    private Journal(JournalType type, String businessReference, UUID merchantId, UUID paymentId, UUID refundId,
            UUID reversedJournalId, String currency, Instant createdAt) {
        this.id = UUID.randomUUID();
        this.type = type;
        this.businessReference = businessReference;
        this.merchantId = merchantId;
        this.paymentId = paymentId;
        this.refundId = refundId;
        this.reversedJournalId = reversedJournalId;
        this.currency = currency;
        this.createdAt = createdAt;
        this.isNew = true;
    }

    public static String paymentReference(UUID paymentId) {
        return "PAYMENT:" + paymentId;
    }

    public static String refundReference(UUID refundId) {
        return "REFUND:" + refundId;
    }

    /**
     * Debit clearing for the full amount; credit merchant payable (amount - fee) and platform fee revenue.
     * A fee that rounds to zero produces no fee entry, because entry amounts must be positive.
     */
    static Journal forPayment(UUID paymentId, UUID merchantId, BigDecimal amount, BigDecimal fee, String currency,
            Instant now) {
        Journal journal = new Journal(JournalType.PAYMENT, paymentReference(paymentId), merchantId, paymentId, null,
                null, currency, now);
        journal.add(Account.CLEARING, EntryDirection.DEBIT, amount);
        journal.add(Account.MERCHANT_PAYABLE, EntryDirection.CREDIT, amount.subtract(fee));
        if (fee.signum() > 0) {
            journal.add(Account.PLATFORM_FEE_REVENUE, EntryDirection.CREDIT, fee);
        }
        journal.verifyBalanced();
        return journal;
    }

    /** Mirror image of this journal, including the originally calculated fee. */
    Journal reversal(UUID refundId, Instant now) {
        if (type != JournalType.PAYMENT) {
            throw new IllegalStateException("Only payment journals can be reversed");
        }
        Journal reversal = new Journal(JournalType.REFUND_REVERSAL, refundReference(refundId), merchantId, paymentId,
                refundId, id, currency, now);
        for (JournalEntry entry : entries) {
            reversal.add(entry.getAccount(), entry.getDirection().opposite(), entry.getAmount());
        }
        reversal.verifyBalanced();
        return reversal;
    }

    /** Sum of this journal's entries on one account (zero if the account has no entry). */
    public BigDecimal accountTotal(Account account) {
        return entries.stream()
                .filter(entry -> entry.getAccount() == account)
                .map(JournalEntry::getAmount)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    BigDecimal total(EntryDirection direction) {
        return entries.stream()
                .filter(entry -> entry.getDirection() == direction)
                .map(JournalEntry::getAmount)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private void add(Account account, EntryDirection direction, BigDecimal amount) {
        entries.add(new JournalEntry(this, account, direction, amount, currency));
    }

    private void verifyBalanced() {
        if (entries.size() < 2 || total(EntryDirection.DEBIT).compareTo(total(EntryDirection.CREDIT)) != 0) {
            throw new IllegalStateException("Unbalanced journal " + businessReference);
        }
    }

    @PostLoad
    @PostPersist
    void markNotNew() {
        isNew = false;
    }

    @Override
    public UUID getId() {
        return id;
    }

    @Override
    public boolean isNew() {
        return isNew;
    }

    public String getBusinessReference() {
        return businessReference;
    }

    public JournalType getType() {
        return type;
    }

    public UUID getMerchantId() {
        return merchantId;
    }

    public UUID getPaymentId() {
        return paymentId;
    }

    public UUID getRefundId() {
        return refundId;
    }

    public UUID getReversedJournalId() {
        return reversedJournalId;
    }

    public String getCurrency() {
        return currency;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public List<JournalEntry> getEntries() {
        return Collections.unmodifiableList(entries);
    }
}
