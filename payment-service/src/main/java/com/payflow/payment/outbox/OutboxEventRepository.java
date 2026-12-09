package com.payflow.payment.outbox;

import java.util.List;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface OutboxEventRepository extends JpaRepository<OutboxEvent, UUID> {

    /** Oldest unpublished events first; SKIP LOCKED keeps an accidental second publisher from double-sending. */
    @Query(value = """
            select * from outbox_events
            where published_at is null
            order by sequence_number
            limit :limit
            for update skip locked""", nativeQuery = true)
    List<OutboxEvent> lockNextBatch(@Param("limit") int limit);

    List<OutboxEvent> findByAggregateIdOrderBySequenceNumber(UUID aggregateId);

    long countByPublishedAtIsNull();
}
