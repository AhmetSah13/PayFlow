package com.payflow.ledger.journal;

import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;

interface JournalRepository extends JpaRepository<Journal, UUID> {

    @EntityGraph(attributePaths = "entries")
    Optional<Journal> findByBusinessReference(String businessReference);

    @EntityGraph(attributePaths = "entries")
    Optional<Journal> findByPaymentIdAndType(UUID paymentId, JournalType type);

    boolean existsByReversedJournalId(UUID reversedJournalId);

    long countByPaymentId(UUID paymentId);
}
