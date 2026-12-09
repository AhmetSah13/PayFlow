package com.payflow.ledger.journal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import com.payflow.ledger.journal.LedgerService.PaymentPosting;
import com.payflow.ledger.journal.LedgerService.RefundReversal;
import com.payflow.ledger.support.Concurrently;
import com.payflow.ledger.support.Concurrently.Outcome;
import com.payflow.ledger.support.IntegrationTestBase;

class LedgerServiceIntegrationTest extends IntegrationTestBase {

    @Autowired
    private LedgerService ledger;
    @Autowired
    private JournalRepository journals;
    @Autowired
    private JdbcTemplate jdbc;

    @Test
    void postsBalancedPaymentJournalAndUpdatesMerchantBalance() {
        UUID merchantId = UUID.randomUUID();

        Journal journal = ledger.recordPayment(posting(UUID.randomUUID(), merchantId, "1250.00"));

        Journal stored = journals.findByBusinessReference(journal.getBusinessReference()).orElseThrow();
        assertThat(stored.getEntries()).hasSize(3);
        assertThat(stored.total(EntryDirection.DEBIT)).isEqualByComparingTo("1250.00")
                .isEqualByComparingTo(stored.total(EntryDirection.CREDIT));
        assertThat(ledger.merchantPayableBalance(merchantId)).isEqualByComparingTo("1225.00");
    }

    @Test
    void duplicatePostingReturnsOriginalJournal() {
        UUID paymentId = UUID.randomUUID();
        UUID merchantId = UUID.randomUUID();

        Journal first = ledger.recordPayment(posting(paymentId, merchantId, "100.00"));
        Journal second = ledger.recordPayment(posting(paymentId, merchantId, "100"));

        assertThat(second.getId()).isEqualTo(first.getId());
        assertThat(journals.countByPaymentId(paymentId)).isEqualTo(1);
        assertThat(ledger.merchantPayableBalance(merchantId)).isEqualByComparingTo("98.00");
    }

    @Test
    void concurrentDuplicatePostingsCreateOneJournal() throws Exception {
        UUID paymentId = UUID.randomUUID();
        UUID merchantId = UUID.randomUUID();

        List<Outcome<Journal>> outcomes = Concurrently.run(8,
                i -> () -> ledger.recordPayment(posting(paymentId, merchantId, "300.00")));

        assertThat(outcomes).allSatisfy(o -> assertThat(o.error()).isNull());
        assertThat(outcomes).extracting(o -> o.result().getId()).containsOnly(outcomes.getFirst().result().getId());
        assertThat(journals.countByPaymentId(paymentId)).isEqualTo(1);
    }

    @Test
    void duplicateWithDifferentAmountIsRejected() {
        UUID paymentId = UUID.randomUUID();
        UUID merchantId = UUID.randomUUID();
        ledger.recordPayment(posting(paymentId, merchantId, "100.00"));

        assertThatThrownBy(() -> ledger.recordPayment(posting(paymentId, merchantId, "200.00")))
                .isInstanceOf(LedgerRejectedException.class)
                .extracting(e -> ((LedgerRejectedException) e).reason()).isEqualTo("CONFLICTING_DUPLICATE");
    }

    @Test
    void rejectsInvalidPostings() {
        assertThatThrownBy(() -> ledger.recordPayment(posting(UUID.randomUUID(), UUID.randomUUID(), "1.001")))
                .extracting(e -> ((LedgerRejectedException) e).reason()).isEqualTo("INVALID_AMOUNT");
        assertThatThrownBy(() -> ledger.recordPayment(
                new PaymentPosting(UUID.randomUUID(), UUID.randomUUID(), BigDecimal.TEN, "USD")))
                .extracting(e -> ((LedgerRejectedException) e).reason()).isEqualTo("UNSUPPORTED_CURRENCY");
    }

    @Test
    void fullRefundReversesOriginalJournalIncludingFee() {
        UUID paymentId = UUID.randomUUID();
        UUID merchantId = UUID.randomUUID();
        Journal original = ledger.recordPayment(posting(paymentId, merchantId, "1250.00"));

        Journal reversal = ledger.recordRefundReversal(new RefundReversal(UUID.randomUUID(), paymentId, merchantId));

        assertThat(reversal.getReversedJournalId()).isEqualTo(original.getId());
        assertThat(reversal.total(EntryDirection.DEBIT)).isEqualByComparingTo("1250.00");
        assertThat(ledger.merchantPayableBalance(merchantId)).isEqualByComparingTo("0.00");
        BigDecimal feeRevenue = jdbc.queryForObject("""
                select coalesce(sum(case when e.direction = 'CREDIT' then e.amount else -e.amount end), 0)
                from journal_entries e join journals j on j.id = e.journal_id
                where j.payment_id = ? and e.account = 'PLATFORM_FEE_REVENUE'""", BigDecimal.class, paymentId);
        assertThat(feeRevenue).isEqualByComparingTo("0.00");
    }

    @Test
    void paymentCanOnlyBeReversedOnce() {
        UUID paymentId = UUID.randomUUID();
        UUID merchantId = UUID.randomUUID();
        UUID refundId = UUID.randomUUID();
        ledger.recordPayment(posting(paymentId, merchantId, "50.00"));

        Journal first = ledger.recordRefundReversal(new RefundReversal(refundId, paymentId, merchantId));
        Journal duplicate = ledger.recordRefundReversal(new RefundReversal(refundId, paymentId, merchantId));

        assertThat(duplicate.getId()).isEqualTo(first.getId());
        assertThatThrownBy(() -> ledger.recordRefundReversal(new RefundReversal(UUID.randomUUID(), paymentId, merchantId)))
                .extracting(e -> ((LedgerRejectedException) e).reason()).isEqualTo("ALREADY_REVERSED");
        assertThat(journals.countByPaymentId(paymentId)).isEqualTo(2);
    }

    @Test
    void reversalRequiresAnOriginalJournalOfTheSameMerchant() {
        UUID paymentId = UUID.randomUUID();
        assertThatThrownBy(() -> ledger.recordRefundReversal(
                new RefundReversal(UUID.randomUUID(), paymentId, UUID.randomUUID())))
                .extracting(e -> ((LedgerRejectedException) e).reason()).isEqualTo("ORIGINAL_JOURNAL_NOT_FOUND");

        ledger.recordPayment(posting(paymentId, UUID.randomUUID(), "10.00"));
        assertThatThrownBy(() -> ledger.recordRefundReversal(
                new RefundReversal(UUID.randomUUID(), paymentId, UUID.randomUUID())))
                .extracting(e -> ((LedgerRejectedException) e).reason()).isEqualTo("MERCHANT_MISMATCH");
    }

    @Test
    void databaseRejectsUpdatesAndDeletesOfFinancialRecords() {
        Journal journal = ledger.recordPayment(posting(UUID.randomUUID(), UUID.randomUUID(), "10.00"));

        assertThatThrownBy(() -> jdbc.update("update journal_entries set amount = 1 where journal_id = ?",
                journal.getId())).hasMessageContaining("Ledger records are immutable");
        assertThatThrownBy(() -> jdbc.update("delete from journals where id = ?", journal.getId()))
                .hasMessageContaining("Ledger records are immutable");
    }

    private static PaymentPosting posting(UUID paymentId, UUID merchantId, String amount) {
        return new PaymentPosting(paymentId, merchantId, new BigDecimal(amount), "TRY");
    }
}
