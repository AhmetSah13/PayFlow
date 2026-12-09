package com.payflow.ledger.journal;

import java.math.BigDecimal;
import java.time.Clock;
import java.util.Optional;
import java.util.UUID;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Ledger operations. Each posting is keyed by a unique business reference, so repeating an operation
 * (e.g. a duplicate message in Phase 3) returns the original journal instead of posting twice.
 * Since Phase 3 they are invoked by the Kafka consumer ({@code com.payflow.ledger.posting}) inside its transaction;
 * every {@link LedgerRejectedException} is raised before anything is written.
 */
@Service
public class LedgerService {

    static final String SUPPORTED_CURRENCY = "TRY";
    private static final int MONEY_SCALE = 2;

    private final JournalRepository journals;
    private final JournalEntryRepository entries;
    private final PlatformFeePolicy feePolicy;
    private final TransactionTemplate transaction;
    private final Clock clock;

    LedgerService(JournalRepository journals, JournalEntryRepository entries, PlatformFeePolicy feePolicy,
            TransactionTemplate transaction, Clock clock) {
        this.journals = journals;
        this.entries = entries;
        this.feePolicy = feePolicy;
        this.transaction = transaction;
        this.clock = clock;
    }

    public record PaymentPosting(UUID paymentId, UUID merchantId, BigDecimal amount, String currency) {
    }

    public record RefundReversal(UUID refundId, UUID paymentId, UUID merchantId) {
    }

    public Journal recordPayment(PaymentPosting request) {
        validate(request);
        // Exact: validation guarantees at most two decimals.
        PaymentPosting posting = new PaymentPosting(request.paymentId(), request.merchantId(),
                request.amount().setScale(MONEY_SCALE), request.currency());
        String reference = Journal.paymentReference(posting.paymentId());
        Optional<Journal> existing = journals.findByBusinessReference(reference);
        if (existing.isPresent()) {
            return requireSamePosting(existing.get(), posting);
        }
        try {
            return transaction.execute(status -> journals.saveAndFlush(Journal.forPayment(posting.paymentId(),
                    posting.merchantId(), posting.amount(), feePolicy.feeFor(posting.amount()), posting.currency(),
                    clock.instant())));
        } catch (DataIntegrityViolationException concurrentDuplicate) {
            return journals.findByBusinessReference(reference)
                    .map(journal -> requireSamePosting(journal, posting))
                    .orElseThrow(() -> concurrentDuplicate);
        }
    }

    public Journal recordRefundReversal(RefundReversal reversal) {
        return recordRefundReversal(reversal, null, null);
    }

    /**
     * Full refund reversal. When {@code refundAmount} is given it must equal the original payment amount
     * (partial refunds are out of scope), otherwise the reversal is rejected before anything is written.
     */
    public Journal recordRefundReversal(RefundReversal reversal, BigDecimal refundAmount, String currency) {
        String reference = Journal.refundReference(reversal.refundId());
        Optional<Journal> existing = journals.findByBusinessReference(reference);
        if (existing.isPresent()) {
            return requireSameReversal(existing.get(), reversal);
        }
        Journal original = journals.findByPaymentIdAndType(reversal.paymentId(), JournalType.PAYMENT)
                .orElseThrow(() -> new LedgerRejectedException("ORIGINAL_JOURNAL_NOT_FOUND",
                        "No payment journal exists for payment " + reversal.paymentId()));
        if (!original.getMerchantId().equals(reversal.merchantId())) {
            throw new LedgerRejectedException("MERCHANT_MISMATCH", "Refund merchant does not own the payment");
        }
        if (refundAmount != null && (refundAmount.compareTo(original.total(EntryDirection.DEBIT)) != 0
                || !original.getCurrency().equals(currency))) {
            throw new LedgerRejectedException("AMOUNT_MISMATCH",
                    "Refund amount does not equal the original payment amount");
        }
        if (journals.existsByReversedJournalId(original.getId())) {
            throw alreadyReversed(reversal.paymentId());
        }
        try {
            return transaction.execute(status ->
                    journals.saveAndFlush(original.reversal(reversal.refundId(), clock.instant())));
        } catch (DataIntegrityViolationException concurrentReversal) {
            return journals.findByBusinessReference(reference)
                    .map(journal -> requireSameReversal(journal, reversal))
                    .orElseThrow(() -> alreadyReversed(reversal.paymentId()));
        }
    }

    @Transactional(readOnly = true)
    public Page<JournalEntry> entries(UUID merchantId, Pageable pageable) {
        return entries.findByMerchant(merchantId, pageable);
    }

    @Transactional(readOnly = true)
    public BigDecimal merchantPayableBalance(UUID merchantId) {
        return entries.merchantPayableBalance(merchantId).setScale(MONEY_SCALE);
    }

    private static void validate(PaymentPosting posting) {
        if (!SUPPORTED_CURRENCY.equals(posting.currency())) {
            throw new LedgerRejectedException("UNSUPPORTED_CURRENCY", "Only TRY is supported");
        }
        if (posting.amount() == null || posting.amount().signum() <= 0 || posting.amount().scale() > MONEY_SCALE) {
            throw new LedgerRejectedException("INVALID_AMOUNT", "Amount must be positive with at most 2 decimals");
        }
    }

    /** A duplicate is only harmless if it describes the same financial fact. */
    private static Journal requireSamePosting(Journal journal, PaymentPosting posting) {
        BigDecimal postedAmount = journal.total(EntryDirection.DEBIT);
        if (!journal.getMerchantId().equals(posting.merchantId()) || postedAmount.compareTo(posting.amount()) != 0) {
            throw new LedgerRejectedException("CONFLICTING_DUPLICATE",
                    "Payment " + posting.paymentId() + " was already posted with different values");
        }
        return journal;
    }

    private static Journal requireSameReversal(Journal journal, RefundReversal reversal) {
        if (!journal.getPaymentId().equals(reversal.paymentId())
                || !journal.getMerchantId().equals(reversal.merchantId())) {
            throw new LedgerRejectedException("CONFLICTING_DUPLICATE",
                    "Refund " + reversal.refundId() + " was already posted with different values");
        }
        return journal;
    }

    private static LedgerRejectedException alreadyReversed(UUID paymentId) {
        return new LedgerRejectedException("ALREADY_REVERSED", "Payment " + paymentId + " was already reversed");
    }
}
