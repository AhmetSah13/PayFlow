package com.payflow.payment.idempotency;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import com.payflow.payment.error.ApiException;

/**
 * Persistent idempotency keyed by (merchant, operation, key). The stored SHA-256 request fingerprint
 * distinguishes a safe retry (same request) from key reuse with a different request (HTTP 409).
 */
@Service
public class IdempotencyService {

    private final IdempotencyRecordRepository records;
    private final Clock clock;

    IdempotencyService(IdempotencyRecordRepository records, Clock clock) {
        this.records = records;
        this.clock = clock;
    }

    /**
     * Returns the resource created by an earlier identical request, if any.
     *
     * @throws ApiException 409 if the key was used for a different request
     */
    public Optional<UUID> findExistingResource(UUID merchantId, IdempotencyOperation operation, String key,
            String fingerprint) {
        return records.findByMerchantIdAndOperationAndIdempotencyKey(merchantId, operation, key)
                .map(existing -> {
                    if (!existing.getRequestFingerprint().equals(fingerprint)) {
                        throw new ApiException(HttpStatus.CONFLICT, "idempotency-key-reused",
                                "Idempotency key reused",
                                "The Idempotency-Key was already used with a different request payload.");
                    }
                    return existing.getResourceId();
                });
    }

    /**
     * Stores the key in the caller's transaction and flushes immediately, so a concurrent duplicate
     * surfaces here as a {@code DataIntegrityViolationException} on the unique scope constraint.
     */
    public void record(UUID merchantId, IdempotencyOperation operation, String key, String fingerprint,
            UUID resourceId) {
        records.saveAndFlush(new IdempotencyRecord(merchantId, operation, key, fingerprint, resourceId,
                clock.instant()));
    }

    /** SHA-256 over a canonical, already-normalised representation of the request. */
    public static String fingerprint(String canonicalRequest) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256")
                    .digest(canonicalRequest.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 not available", e);
        }
    }
}
