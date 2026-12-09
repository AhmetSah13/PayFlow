package com.payflow.ledger.journal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class JournalTest {

    private static final Instant NOW = Instant.parse("2026-12-08T10:00:00Z");
    private final PlatformFeePolicy feePolicy = new PlatformFeePolicy(new BigDecimal("0.02"));

    @Test
    void paymentJournalMatchesSpecificationExample() {
        Journal journal = payment(new BigDecimal("1250.00"));

        assertThat(journal.getEntries())
                .extracting(JournalEntry::getAccount, JournalEntry::getDirection, e -> e.getAmount().toPlainString())
                .containsExactly(
                        tuple(Account.CLEARING, EntryDirection.DEBIT, "1250.00"),
                        tuple(Account.MERCHANT_PAYABLE, EntryDirection.CREDIT, "1225.00"),
                        tuple(Account.PLATFORM_FEE_REVENUE, EntryDirection.CREDIT, "25.00"));
        assertThat(journal.total(EntryDirection.DEBIT)).isEqualByComparingTo(journal.total(EntryDirection.CREDIT));
    }

    @ParameterizedTest
    @CsvSource({"10.05, 0.20", "0.25, 0.01", "0.24, 0.00", "999999.99, 20000.00"})
    void feeIsRoundedHalfUpToTwoDecimals(String amount, String expectedFee) {
        assertThat(feePolicy.feeFor(new BigDecimal(amount))).isEqualByComparingTo(expectedFee);
    }

    @Test
    void zeroFeeProducesNoFeeEntryAndStaysBalanced() {
        Journal journal = payment(new BigDecimal("0.24"));

        assertThat(journal.getEntries()).extracting(JournalEntry::getAccount)
                .containsExactly(Account.CLEARING, Account.MERCHANT_PAYABLE);
        assertThat(journal.total(EntryDirection.DEBIT)).isEqualByComparingTo(journal.total(EntryDirection.CREDIT));
    }

    @Test
    void reversalMirrorsEveryEntryIncludingTheOriginalFee() {
        Journal original = payment(new BigDecimal("1250.00"));

        Journal reversal = original.reversal(UUID.randomUUID(), NOW);

        assertThat(reversal.getType()).isEqualTo(JournalType.REFUND_REVERSAL);
        assertThat(reversal.getReversedJournalId()).isEqualTo(original.getId());
        assertThat(reversal.getEntries())
                .extracting(JournalEntry::getAccount, JournalEntry::getDirection, e -> e.getAmount().toPlainString())
                .containsExactly(
                        tuple(Account.CLEARING, EntryDirection.CREDIT, "1250.00"),
                        tuple(Account.MERCHANT_PAYABLE, EntryDirection.DEBIT, "1225.00"),
                        tuple(Account.PLATFORM_FEE_REVENUE, EntryDirection.DEBIT, "25.00"));
    }

    @Test
    void reversalCannotBeReversed() {
        Journal reversal = payment(BigDecimal.TEN).reversal(UUID.randomUUID(), NOW);

        assertThatThrownBy(() -> reversal.reversal(UUID.randomUUID(), NOW)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void rejectsInvalidFeeRate() {
        assertThatThrownBy(() -> new PlatformFeePolicy(BigDecimal.ONE)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new PlatformFeePolicy(new BigDecimal("-0.01")))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private Journal payment(BigDecimal amount) {
        return Journal.forPayment(UUID.randomUUID(), UUID.randomUUID(), amount, feePolicy.feeFor(amount), "TRY", NOW);
    }
}
