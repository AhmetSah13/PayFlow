package com.payflow.ledger.journal;

import java.math.BigDecimal;
import java.util.UUID;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

interface JournalEntryRepository extends JpaRepository<JournalEntry, Long> {

    @Query(value = """
            select e from JournalEntry e join fetch e.journal j
            where j.merchantId = :merchantId
            order by j.createdAt desc, e.id asc""",
            countQuery = "select count(e) from JournalEntry e where e.journal.merchantId = :merchantId")
    Page<JournalEntry> findByMerchant(@Param("merchantId") UUID merchantId, Pageable pageable);

    /** Credits minus debits on the merchant payable account. */
    @Query("""
            select coalesce(sum(case when e.direction = com.payflow.ledger.journal.EntryDirection.CREDIT
                                     then e.amount else -e.amount end), 0)
            from JournalEntry e
            where e.journal.merchantId = :merchantId
              and e.account = com.payflow.ledger.journal.Account.MERCHANT_PAYABLE""")
    BigDecimal merchantPayableBalance(@Param("merchantId") UUID merchantId);
}
