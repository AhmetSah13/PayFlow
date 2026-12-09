/**
 * Versioned Kafka event contracts shared between PayFlow services.
 * <p>
 * Contains only small immutable event records, the envelope, event type names and topic names.
 * It must never contain JPA entities, repositories or business services.
 * Messages are JSON documents of {@link com.payflow.contracts.EventEnvelope}; the {@code payload}
 * type is selected by {@code eventType} and {@code schemaVersion}.
 */
package com.payflow.contracts;
