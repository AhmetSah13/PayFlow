package com.payflow.payment.messaging;

import java.time.Instant;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface ProcessedEventRepository extends JpaRepository<ProcessedEvent, UUID> {

    /**
     * Returns 1 if the event was not processed before, 0 for a duplicate. A concurrent transaction inserting the
     * same id blocks here until the first one commits (then 0) or rolls back (then 1).
     */
    @Modifying
    @Query(value = """
            insert into processed_events (event_id, event_type, processed_at)
            values (:eventId, :eventType, :processedAt)
            on conflict (event_id) do nothing""", nativeQuery = true)
    int insertIfAbsent(@Param("eventId") UUID eventId, @Param("eventType") String eventType,
            @Param("processedAt") Instant processedAt);
}
