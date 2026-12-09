# PayFlow — Master Plan (concise)

**PayFlow — Event-Driven Payment Processing Platform.** A professional portfolio project that
demonstrates Java/Spring Boot microservices, distributed systems, fintech backend practices,
security, testing and DevOps. It is not a real financial institution or payment processor.
Priorities: working features, clean architecture, reproducibility, reasonable effort. No overengineering.

## Engineering rules

- Simplest implementation that meets each requirement; stable, free, pinned dependencies and images.
- Maven Wrapper, multi-module reactor; every service independently runnable and deployable.
- English identifiers/docs/commits; constructor injection; records for immutable DTOs.
- Bean Validation; RFC 9457 Problem Details; domain logic separate from controllers.
- No shared JPA entities/repositories; no cross-service database access.
- Flyway migrations + Hibernate schema validation.
- BigDecimal / NUMERIC for money, UTC timestamps, explicit currency.
- Never real card numbers, CVV, bank credentials or payment data. Never commit secrets or `.env`.
- Isolated test databases and volumes. No fabricated results. No paid services.
- No commit/push until explicitly instructed.

## Stack

Java 21, Spring Boot 4.1.x, Spring Cloud 2025.1.x, Spring Data JPA/Hibernate, Bean Validation.
Spring Cloud Gateway, Eureka, LoadBalancer, OpenFeign (one sync call), Resilience4j.
Kafka (KRaft), keyed messages, consumer groups, retry + DLT, transactional outbox, consumer dedup,
saga + compensation, idempotency keys. PostgreSQL (DB per service), Flyway, Redis, pessimistic locking,
DB constraints. Spring Security, Keycloak, OAuth2/OIDC, JWT resource servers, RBAC, merchant isolation,
HMAC-SHA256 webhooks. JUnit, Mockito, Testcontainers, REST Assured, WireMock. Actuator, Micrometer,
Prometheus, Grafana, OpenTelemetry, Jaeger. Docker, Compose, GitHub Actions, GHCR, Springdoc, Mermaid.
If a technology is incompatible with the release train, report it and propose the smallest compatible alternative.

## Architecture

Monorepo: `merchant-service`, `payment-service`, `ledger-service`, `webhook-service`,
`api-gateway`, `discovery-server`, `event-contracts` (event records only).
Infrastructure: one PostgreSQL container with `merchant_db`, `payment_db`, `ledger_db`, `webhook_db`,
`keycloak_db` (separate credentials), Redis, Kafka, Keycloak, Prometheus, Grafana, Jaeger
(observability in an optional Compose profile), demo webhook receiver.
The gateway is the primary entry point; DB/Kafka/internal ports are not exposed;
admin dashboards are local-only.

## Services

**Merchant** (Phase 2): admin-only create/suspend; ACTIVE/SUSPENDED; mapping to a verified Keycloak subject;
internal status check used by Payment via Eureka + LoadBalancer + OpenFeign + Resilience4j.
Merchant Service unavailable → controlled 503; never approve with unverifiable status.

**Payment** (core Phase 2, distributed Phase 3): simulated payments (`pm_test_success`, `pm_test_declined`),
retrieval, listing, single full refund, refund status, lifecycle PENDING/SUCCEEDED/FAILED for both payments
and refunds. TRY only, UUIDs. Payment succeeds only after ledger confirmation. `Idempotency-Key` scoped
to merchant + operation with request fingerprint: same request → same result, different payload → 409,
concurrent requests → no duplicates. Refund at most once (constraints/locking).

**Ledger** (core Phase 2, Kafka Phase 3): balanced double-entry journals; e.g. 1250 TRY with 2% fee →
debit clearing 1250, credit merchant payable 1225, credit fee revenue 25. Full refunds reverse the original
journal including fee. Immutable journals; unique business operation id; duplicate events never duplicate entries.

**Webhook** (Phase 3): consume final payment/refund events; one delivery record per event + destination;
signed POST (event id, timestamp, HMAC-SHA256, stable JSON), timeouts, bounded retry, history.
Allowlisted/preconfigured destinations only (no SSRF). Demo receiver verifies signatures in constant time.

## Distributed processing (Phase 3)

Versioned events: PaymentAuthorized, PaymentDeclined, LedgerPosted, LedgerRejected, PaymentSucceeded,
PaymentFailed, RefundRequested, RefundLedgerPosted, RefundLedgerRejected, RefundSucceeded, RefundFailed.
About two main topics plus DLTs. Envelope: eventId, eventType, schemaVersion, aggregateId, merchantId,
correlationId, occurredAt, payload. Key = paymentId. No global ordering assumptions.
Consumer dedup marker stored in the same local transaction as domain changes. Controlled retries + DLT.
Transactional outbox in Payment and Ledger; scheduled publisher; mark published after broker ack;
recovery after restart; at-least-once; single publisher instance (documented limitation); no Debezium.
Saga: persistent state machine in Payment. Decline → FAILED without journal. Definitive ledger rejection →
void simulated authorization, FAILED (deterministic test). Temporary failures stay recoverable.
Refund: PENDING → outbox → reversal journal → final state → webhook.

## Security

Keycloak with reproducible dev realm; roles ADMIN, MERCHANT; seeded synthetic accounts; no real credentials.
Resource servers validate signature, issuer, audience, expiry. Merchant isolation via token claims and
trusted ownership mapping. Secured internal endpoints. Redis rate limiting keyed by authenticated identity.
No second API-key system; no unrestricted management endpoints.

## Public API (target)

`POST /api/v1/merchants`, `GET /api/v1/merchants/me`, `PATCH /api/v1/merchants/{id}/status`,
`POST /api/v1/payments`, `GET /api/v1/payments`, `GET /api/v1/payments/{id}`,
`POST /api/v1/payments/{id}/refunds`, `GET /api/v1/refunds/{id}`, `GET /api/v1/ledger/entries`,
`GET /api/v1/ledger/balance`, `GET /api/v1/webhooks/deliveries`.
Async operations return 202 with id + status; paginated lists; OpenAPI docs.

## Testing

Unit: money calculations, state transitions, refund validation, ledger balance, webhook signing.
Testcontainers: PostgreSQL, Kafka, Redis. REST Assured: auth, payments, idempotency, refunds.
WireMock: merchant timeout/failure, webhook failure/retry.
Critical scenarios: success, decline, duplicate and concurrent requests, conflicting key, cross-merchant access,
balanced journal, duplicate event, refund success, duplicate/concurrent refund, broker outage + outbox recovery,
ledger rejection + compensation, merchant service down, signed webhook + retry. Few, high-value tests.

## Observability (Phase 4)

Actuator, Micrometer, Prometheus, one Grafana dashboard, OpenTelemetry + Jaeger, structured logs,
correlation ids, trace propagation over HTTP and Kafka. Verify real traces and metrics. No ELK.

## DevOps

Pinned images, health checks, env-based config, safe examples, persistent DB storage, isolated test resources,
reproducible startup, Maven Wrapper builds, GitHub Actions CI, GHCR publishing. Optional monitoring profile.
No Kubernetes or cloud.

## Phases

1. **Foundation** — environment, modules, dependencies, minimal apps, DB separation, Redis, Kafka, Eureka,
   Gateway, Keycloak + JWT, one protected diagnostic endpoint, discovery + routing verification,
   health checks, Compose, minimal CI, docs.
2. **Core business** — merchant, payment/refund model, simulated provider, ledger + reversals,
   Feign + Resilience4j, migrations, essential tests.
3. **Distributed systems** — Kafka events, outbox, idempotency, consumer dedup, saga, compensation, DLT, webhooks.
4. **Quality & observability** — Testcontainers, REST Assured, WireMock, Prometheus, Grafana, OTel, Jaeger, E2E.
5. **Portfolio release** — Docker smoke tests, dependency checks, API docs, README, diagrams,
   CI + GHCR verification, confidentiality checks, release prep.

## Excluded

Real payments, real card data, banking integrations, frontend, partial refunds, multi-currency, fraud,
KYC/AML, PCI claims, Kubernetes, cloud deployment, Elasticsearch, event sourcing, Debezium,
generic workflow engines, large refactors, unnecessary patterns.
