package com.payflow.payment.idempotency;

import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;

interface IdempotencyRecordRepository extends JpaRepository<IdempotencyRecord, UUID> {

    Optional<IdempotencyRecord> findByMerchantIdAndOperationAndIdempotencyKey(UUID merchantId,
            IdempotencyOperation operation, String idempotencyKey);
}
