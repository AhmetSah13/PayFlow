package com.payflow.webhook.delivery;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface WebhookDeliveryRepository extends JpaRepository<WebhookDelivery, UUID> {

    /** Returns 1 if a new delivery was created, 0 if one already exists for this event and destination. */
    @Modifying
    @Query(value = """
            insert into webhook_deliveries (id, event_id, event_type, merchant_id, destination, payload, status,
                attempt_count, next_attempt_at, created_at, updated_at, version, trace_parent)
            values (:id, :eventId, :eventType, :merchantId, :destination, :payload, 'PENDING', 0, :now, :now, :now, 0,
                :traceParent)
            on conflict (event_id, destination) do nothing""", nativeQuery = true)
    int insertIfAbsent(@Param("id") UUID id, @Param("eventId") UUID eventId, @Param("eventType") String eventType,
            @Param("merchantId") UUID merchantId, @Param("destination") String destination,
            @Param("payload") String payload, @Param("now") Instant now, @Param("traceParent") String traceParent);

    @Query(value = """
            select id from webhook_deliveries
            where status = 'PENDING' and next_attempt_at <= :now
            order by next_attempt_at
            limit :limit""", nativeQuery = true)
    List<UUID> findDueIds(@Param("now") Instant now, @Param("limit") int limit);

    /** Locks a due delivery; SKIP LOCKED makes a concurrent dispatcher skip it instead of sending it twice. */
    @Query(value = """
            select * from webhook_deliveries
            where id = :id and status = 'PENDING' and next_attempt_at <= :now
            for update skip locked""", nativeQuery = true)
    Optional<WebhookDelivery> lockDue(@Param("id") UUID id, @Param("now") Instant now);

    Page<WebhookDelivery> findByMerchantIdOrderByCreatedAtDesc(UUID merchantId, Pageable pageable);

    List<WebhookDelivery> findByEventId(UUID eventId);
}
