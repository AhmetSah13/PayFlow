# PayFlow — Project Status

| Phase | Status |
|---|---|
| 1 — Foundation | **Done, verified 2026-12-08** |
| 2 — Core Business | **Done, verified 2026-12-09** |
| 3 — Distributed Systems | **Done, verified 2026-12-09** |
| 4 — Quality & Observability | **Done, verified 2026-12-09** |
| 5 — Portfolio Release | **Done, verified 2026-12-09** (not yet committed or pushed) |

## Phase 5 — release preparation (2026-12-09)

### Implemented

- **Swagger UI** in the gateway (`springdoc-openapi-starter-webflux-ui` 3.2.0, same version as the services):
  `/swagger-ui.html` lists the payment, merchant, ledger and webhook documents (routes `/api-docs/<service>`).
  webhook-service now also publishes an OpenAPI document. Each document declares server `/`, so "Try it out" goes
  through the gateway with the bearer token from **Authorize**. Only the UI, its static files and
  `/v3/api-docs/swagger-config` are public; the gateway's own `/v3/api-docs`, `/internal/**` and every `/api/**`
  call without a token stay 401.
- **README** rewritten for the public repository.
- **CI** (`.github/workflows/build.yml`): Maven verify (JDK 21, Maven cache, Testcontainers) + Compose validation,
  then a 6-service matrix Docker build (`docker/*` actions, GHA layer cache). Images
  `ghcr.io/<owner>/payflow-<service>` are pushed only on `push` to `main` (`latest`, `sha-*`) or `v*` tags
  (`<version>`); pull requests build without pushing. `packages: write` only in the image job.
- `.gitignore`: IDE output (`bin/`, Eclipse files).

### Checks performed

- `./mvnw -B -ntp verify`: BUILD SUCCESS, 89 tests, 0 failures.
- `docker compose config --quiet` (with and without `--profile monitoring`): valid.
- Swagger UI (rebuilt stack, browser): renders, 4 service documents selectable, operations listed, server `/`,
  Authorize available; `/v3/api-docs` and `/internal/v1/merchants/current` → 401.
- `actionlint` 1.7.12 (with shellcheck): no findings.
- Docker Scout (payment-service, api-gateway images): 0 critical; fixable high: `snappy-java` 1.1.10.7 (2),
  `lz4-java` 1.11.2 (1) — transitive via kafka-clients 4.2.2 — and base image `glibc` (1). The two libraries are
  pinned to the patch releases `snappy-java` 1.1.10.12 and `lz4-java` 1.11.4 in the parent POM (payment, ledger
  and webhook tests re-run: 75 tests, 0 failures). `glibc` waits for an updated Temurin base image.
- Secret scan of the files to be committed: no tokens or keys; credentials come from `.env` only.

## Phase 4 — verified results (2026-12-09)

Details: [OBSERVABILITY.md](OBSERVABILITY.md).

### Implemented

- **Metrics:** `micrometer-registry-prometheus` in gateway and the four business services; `/actuator/prometheus`
  only on the Compose network (business service ports are unpublished; the gateway moved actuator to the internal
  management port 9080 and keeps `/livez` / `/readyz` on its published port). HTTP latency histograms; `/actuator`
  requests are not observed. Business metrics (fixed labels, after-commit, process-local): payment and refund
  outcomes, pending outbox events (database gauge), DLT publications, webhook attempts.
- **Tracing:** `spring-boot-starter-opentelemetry` (Micrometer Tracing OTel bridge, OTLP/HTTP to Jaeger),
  `feign-micrometer`, Spring Kafka template/listener observations. Async hand-over: new nullable columns
  `outbox_events.trace_parent` (payment, ledger: `V3`) and `webhook_deliveries.trace_parent` (webhook: `V2`) store
  the W3C traceparent; the outbox publisher and the webhook dispatcher continue that trace (`outbox publish`,
  `webhook delivery` spans). Scheduled-task and Spring Security observations disabled. Correlation id as MDC key
  `correlationId` and span tag `payflow.correlation_id` in the three Kafka listeners.
- **Logging:** ECS JSON console logs in Compose (`LOGGING_STRUCTURED_FORMAT_CONSOLE=ecs`): timestamp, level, logger,
  `service.name`, `traceId`, `spanId`, `correlationId`.
- **Compose profile `monitoring`:** `prom/prometheus:v3.16.0`, `grafana/grafana:13.3.3` (provisioned data source +
  one 10-panel dashboard, anonymous Viewer, login form and basic auth disabled), `jaegertracing/jaeger:2.23.0`
  (in-memory). UIs on 127.0.0.1 (3000, 9090, 16686); new volumes `prometheus-data`, `grafana-data`; existing
  volumes, ports and credentials unchanged; no `.env` change required (optional `TRACING_EXPORT_ENABLED`).
- **E2E:** module `e2e-tests` (REST Assured 6.3.0 — not Boot-managed; same Groovy 5.0.8 as Boot), skipped unless
  `-Pe2e`; `scripts/run-e2e-tests.sh` reads ports and demo passwords from `.env`.
- `verify-phase1.sh`: gateway check now `/readyz` (+ asserts `/actuator/prometheus` is 404 on the published port).

### Checks performed

- `./mvnw -B -ntp verify`: BUILD SUCCESS, **89 tests, 0 failures** (merchant 14, payment 41, ledger 27, webhook 7);
  e2e module compiled, tests skipped. `PaymentSagaIntegrationTest` now also asserts the outbox row's traceparent
  and the Kafka record's `traceparent` header share the trace id, and that the DLT counter counts the two
  dead-lettered invalid messages. Existing tests already consume the DLT topics (payment, ledger, webhook), so no
  extra DLT test was added.
- `scripts/run-e2e-tests.sh`: **8/8 passed** — unauthenticated/malformed token 401; payment SUCCEEDED with balanced
  1250.00/1225.00/25.00 entries; idempotent replay (`Idempotent-Replayed: true`, same id); reused key 409
  `idempotency-key-reused`; declined FAILED without journal; merchant2 gets 404 on read and refund; full refund
  SUCCEEDED with mirrored reversal; second refund 409 `refund-already-exists`. No token in the test output.
- Docker: 14 containers healthy with the profile (11 application + 3 observability); Flyway applied the new
  migrations; all 5 Prometheus targets `up`; every dashboard query returns data (5xx and DLT panels empty because
  no such events occurred). Grafana: anonymous dashboard read 200, `admin/admin` rejected, anonymous data source
  deletion 403. Gateway published port: `/readyz` 200, `/actuator/prometheus` and `/actuator/health` 404.
- Tracing (Jaeger API, real requests): the payment saga is **one trace** across api-gateway → payment-service →
  merchant-service (Feign) → outbox publish → Kafka → ledger-service → outbox → Kafka → payment-service → outbox →
  webhook-service consumer → webhook delivery (19 spans, 1 root, 5 services); a refund is a second trace of the same
  shape. Stored trace ids in `payment_db`, `ledger_db` and `webhook_db` match. After the actuator filter no
  health/scrape root traces remain.
- Logs: ECS JSON with trace ids confirmed; searched the last 15 min of all service logs for JWTs, `Bearer`,
  the signing secret name and passwords — only Kafka config dumps (`ssl.*.password = null`) matched.
- `scripts/verify-phase1.sh`: all checks passed. `scripts/verify-phase3.sh`: **all 50 checks passed** (saga, replay,
  balanced journal, refund + duplicate refund, webhooks + receiver signature checks, isolation, injected ledger
  rejection/compensation, Kafka outage + outbox recovery) — run once, before the final actuator/security-span
  filter change (configuration only; E2E, Phase 1 and Maven were re-run after it).
- Rate limiting: 40 parallel requests → 30 × 200, 10 × 429.
- `verify-phase2.sh` was not re-run (it restarts merchant-service); its isolation and idempotency paths are covered
  by the E2E suite.

### Known limitations

See [OBSERVABILITY.md](OBSERVABILITY.md#known-limitations): process-local counters, in-memory Jaeger, untraced
webhook POST/JDBC/discovery server, events from before Phase 4 start a new trace, a few gateway Eureka/Redis root
spans, 100 % sampling, no alerting. No screenshots were captured.

## Phase 3 — verified results (2026-12-09)

Details of topics, contracts, saga and guarantees: [EVENTS.md](EVENTS.md).

### Implemented

- **event-contracts:** `EventEnvelope` (eventId, eventType, schemaVersion, aggregateId, merchantId, correlationId,
  occurredAt, payload) and ten payload records; topics `payflow.payment-events`, `payflow.ledger-events`
  (3 partitions, key = payment id) and their `-dlt` topics, all created explicitly.
- **Transactional outbox** (payment, ledger): `outbox_events`, scheduled publisher, `published_at` only after the
  broker ack, ordered by `sequence_number`, stops at the first failure.
- **Payment creation** is one local transaction (payment, idempotency record, authorization and outbox event):
  the Phase 2 crash window is gone.
- **Consumer deduplication:** `processed_events` insert (`ON CONFLICT DO NOTHING`) in the same transaction as the
  state change; webhook-service uses the unique (event id, destination) of its delivery records.
- **Saga:** PaymentAuthorized → ledger journal → LedgerPosted → SUCCEEDED → PaymentSucceeded. Declined →
  PaymentFailed (`PAYMENT_DECLINED`, no ledger event). LedgerRejected → void authorization, FAILED
  (`LEDGER_REJECTED:<reason>`), PaymentFailed. Responses are validated (key, aggregate, merchant, amount, state).
- **Refund saga:** RefundRequested → reversal journal (fee included) → RefundLedgerPosted/Rejected →
  RefundSucceeded/Failed. Ledger now also rejects a refund amount that differs from the original (`AMOUNT_MISMATCH`).
- **Retry/DLT:** `DefaultErrorHandler` with exponential back-off (configurable), `InvalidEventException` not
  retried, `DeadLetterPublishingRecoverer` waiting for the DLT ack (failure → redelivery, not commit).
- **Webhook Service:** delivery records, HMAC-SHA256 signature over `timestamp.body`, `PayFlow-Event-Id`/`-Timestamp`/
  `-Signature` headers, connect 2 s / request 5 s timeouts, no redirects, bounded retries (5, exponential), single
  preconfigured destination, merchant-scoped `GET /api/v1/webhooks/deliveries`.
- **Demo receiver** (`infrastructure/webhook-receiver/WebhookReceiver.java`, JDK only, non-root container):
  constant-time signature check on the raw body, ±5 min window, event id header must match the signed body,
  deduplication by event id.
- **Compose:** `kafka-data` volume (`KAFKA_LOG_DIRS=/var/lib/kafka/data`), `webhook-receiver` service,
  `WEBHOOK_SIGNING_SECRET` (added to `.env.example`; `.env` updated with `init-env.sh`). Existing volumes, ports and
  credentials unchanged.

### New migrations, dependencies, services

- Migrations: payment `V2__create_outbox_and_processed_events`, ledger `V2__create_outbox_and_processed_events`,
  webhook `V1__create_webhook_deliveries`. No applied migration was modified.
- Dependencies (all Boot/Cloud-managed, no new versions pinned): `spring-boot-starter-kafka` (Spring Kafka 4.1.3,
  kafka-clients 4.2.2), `testcontainers-kafka` 2.0.5 (test); webhook-service additionally OpenFeign, Resilience4j,
  Testcontainers and WireMock (same versions as payment/ledger).
- Service: `webhook-receiver` (image `eclipse-temurin:21.0.13.1_2-jdk-noble`, already used for builds).

### Checks performed

- `./mvnw -B -ntp verify`: BUILD SUCCESS, **89 tests, 0 failures** (merchant 14, payment 41, ledger 27,
  webhook 7). The 71 Phase 2 tests pass unchanged; integration tests now also start a throwaway
  `apache/kafka:4.2.2` Testcontainer. New tests:
  - Payment (6): authorized event envelope + LedgerPosted → SUCCEEDED, same event redelivered and a second
    confirmation ignored (exactly one PaymentSucceeded); declined → PaymentFailed only; LedgerRejected → VOIDED +
    FAILED, late contradictory LedgerPosted ignored; refund success and refund rejection; malformed and
    wrong-merchant messages → DLT without state change; broker paused → outbox stays pending → published after resume.
  - Ledger (5): PaymentAuthorized → balanced 1250.00/1225.00/25.00 journal + LedgerPosted; 8 concurrent handler calls
    plus Kafka redelivery of one event → 1 journal, 1 marker, 1 LedgerPosted; 3-decimal amount → LedgerRejected and
    no journal; reversal + second refund → RefundLedgerRejected (ALREADY_REVERSED); malformed and conflicting
    duplicate → DLT, nothing posted.
  - Webhook (7): signed delivery (signature recomputed from the raw body, event id header = body id), duplicate
    event and intermediate event → one/no delivery; 500 then 200 → 2 attempts with identical body; 302 → not followed,
    FAILED after 3 attempts; history isolation and 401; malformed → DLT; signer matches an openssl reference vector.
- Docker (`docker compose up -d --build`, postgres volume kept): all 11 containers healthy; Flyway applied the new
  migrations.
- `scripts/verify-phase1.sh`: all checks passed (a first run immediately after start reported 3 services not yet in
  the Eureka response; they appeared ~35 s after registration — known propagation delay — and the re-run passed).
- `scripts/verify-phase3.sh`: **all checks passed** — topics exist; payment SUCCEEDED; replays return the same payment
  with one idempotency record and one PaymentAuthorized event; one balanced journal (1250.00 / 1225.00 / 25.00);
  balance +1225.00; declined FAILED with no journal; refund SUCCEEDED, second refund 409, one reversal, balance back
  to the start; PaymentSucceeded, PaymentFailed and RefundSucceeded webhooks delivered and accepted by the receiver;
  merchant2 cannot see merchant1 deliveries; receiver rejects invalid signature, tampered body, stale timestamp
  (401) and mismatched event id (400); injected ledger rejection → FAILED `LEDGER_REJECTED:INVALID_AMOUNT`,
  authorization VOIDED, no journal, webhook delivered; Kafka stopped → payment accepted, event unpublished →
  container re-created → topics still present, payment SUCCEEDED with a single journal.
- Consistency afterwards: SUCCEEDED payments = PAYMENT journals (3 = 3), SUCCEEDED refunds = reversal journals
  (1 = 1), no unpublished outbox rows, all 8 webhook deliveries SUCCEEDED on the first attempt, all DLT partitions
  empty. The only ERROR log line is the expected producer failure during the Kafka outage step.
- `scripts/verify-phase2.sh` (updated): all checks passed, including the Merchant Service outage and recovery.
- Rate limiting: 40 parallel requests → `/api/v1/webhooks/deliveries` 28 × 200, 11 × 429, 1 × 503;
  `/api/v1/ledger/balance` 20 × 200, 20 × 429. The 503 was webhook-service's discovery cache 28 s after
  verify-phase2 restarted merchant-service (`No servers available`) — the documented safe behaviour.

### Issue found and resolved during verification

The first `verify-phase3.sh` run reported 22 failures that contradicted the database state. Cause: the script exported
`MSYS_NO_PATHCONV=1` globally; the Windows-native `curl` then wrote responses to `D:\tmp` while Git Bash read a stale
`/tmp/payflow-body` from an earlier Phase 2 run. The variable is now set only for `docker` commands, tokens are
refreshed before long sections, and empty event ids fail explicitly. No application change was needed. The real
requests of that run behaved correctly (see the consistency check).

### Pre-Phase-3 records

5 payments created by Phase 2 smoke runs are `PENDING` without outbox events. They are intentionally not replayed or
completed (no unintended journals for historical test operations); `verify-phase3.sh` reports the count.

### Known limitations

See [EVENTS.md](EVENTS.md#known-limitations): at-least-once only, single publisher/dispatcher instance,
no automatic DLT replay (affected operations stay PENDING), no cleanup of outbox/markers/idempotency records,
webhook order not guaranteed, single shared demo destination, contradictions only logged.
The Spring Kafka producer listener logs failed sends at ERROR with a truncated payload (synthetic data only).

## Phase 2 — verified results (2026-12-09)

### Implemented

- **Merchant Service:** merchants (UUID, name, unique Keycloak subject, ACTIVE/SUSPENDED, optimistic locking);
  admin create/list/status change; merchant `GET /me`; internal `GET /internal/v1/merchants/current`
  (resolves the merchant from the forwarded JWT subject; not routed by the gateway).
- **Payment Service:** payments with simulated provider (`pm_test_success` → authorized, stays PENDING;
  `pm_test_declined` → FAILED); persistent simulated authorizations (AUTHORIZED/DECLINED/VOIDED, void operation
  prepared for the Phase 3 saga); persistent idempotency (merchant + operation scope, SHA-256 fingerprint,
  unique constraint); full refund domain with row lock + partial unique index; paginated history.
- **Ledger Service:** balanced immutable journals (payment and refund reversal), 2% fee HALF_UP, unique business
  references, duplicate/concurrent posting protection, single reversal per journal, DB trigger blocking
  UPDATE/DELETE/TRUNCATE, read-only merchant-scoped entries and balance API.
- **Service-to-service:** Payment and Ledger → Merchant via OpenFeign, Eureka, Spring Cloud LoadBalancer and a
  Resilience4j circuit breaker; caller JWT forwarded; connect 1 s / read 2 s timeouts; 503 on failure, no
  "assume active" fallback.
- **Gateway:** OpenAPI documents at `/api-docs/{merchant,payment,ledger}-service`; rate limiting moved from
  default filters to each business route (same limits) so anonymous docs requests are not rejected.
- **Keycloak:** `merchant2.demo` added to the running realm with `kcadm.sh` (`scripts/keycloak-ensure-demo-users.sh`)
  and to the realm import file; no volume reset.

### Selected versions (new)

| Component | Version | Reason |
|---|---|---|
| springdoc-openapi (webmvc-api) | 3.2.0 | Built against Boot 4.1.2; 3.2.1 targets Boot 4.2 |
| WireMock standalone | 3.13.2 | Latest stable (4.x is beta); shaded Jetty |
| Testcontainers (Boot-managed) | 2.0.5 | `testcontainers-postgresql`, package `org.testcontainers.postgresql` |

### Checks performed

- `./mvnw -B -ntp verify`: BUILD SUCCESS, **71 tests, 0 failures**
  (merchant 14, payment 35, ledger 22). Integration tests use throwaway Testcontainers PostgreSQL 17.12;
  Merchant Service is simulated with WireMock.
  - Merchant: creation, duplicate identity 409, validation Problem Details, suspension, internal verification
    returns only the caller's merchant, role checks, pagination bounds.
  - Payment: authorized → PENDING with AUTHORIZED record and forwarded token, declined → FAILED, invalid amounts
    (0, negative, 3 decimals, over limit), USD and card-like input rejected, missing key 400, replay, conflicting
    key 409, merchant-scoped keys, cross-merchant 404, suspended 403, unregistered 403, Merchant Service
    500 → 503, timeout → 503 within the read timeout, open circuit → 503 without a call, 10 concurrent identical
    requests → 1 payment; state transitions (unit).
  - Refund: full refund + replay, second refund 409, non-SUCCEEDED 409, cross-merchant 404, 8 concurrent refunds
    with different keys → 1 refund, partial unique index rejects a second active refund, retry after FAILED.
  - Ledger: 1250.00 → 1250.00/1225.00/25.00, fee rounding cases, zero-fee journal, duplicate and 8 concurrent
    duplicate postings → 1 journal, conflicting duplicate rejected, reversal mirrors fee and zeroes balance,
    single reversal, missing original / merchant mismatch rejected, DB trigger blocks UPDATE and DELETE,
    API merchant isolation, read-only, Merchant Service failure → 503.
- Docker (existing volumes preserved): new images built, all 10 containers healthy; Flyway V1 applied to
  merchant_db, payment_db and ledger_db.
- `scripts/verify-phase1.sh`: all checks passed (regression).
- `scripts/verify-phase2.sh`: all checks passed, twice back-to-back — onboarding of two merchants with real
  tokens, payment 202 PENDING, replay, 409 conflict, declined FAILED, invalid amount 400, cross-merchant 404,
  refund of PENDING payment 409, suspend → 403 → reactivate, ledger balance/entries 200, `/internal/**` blocked
  at the gateway (403), OpenAPI via gateway without `/internal`, Merchant Service stopped → payment and ledger 503
  with `merchant-service-unavailable`, recovery on both discovery paths.
- Rate limiting after the route change: 40 parallel requests → 31 × 200, 9 × 429.

### Issue found and resolved during verification

A second smoke run started immediately after the first received 503 from the gateway on merchant routes.
Evidence: gateway logged `No servers available for service: merchant-service` at 21:01:52 while merchant-service
had been running since 21:01:34 (restart by the previous run's outage test). Cause: Eureka propagation delay
(server response cache, client fetch interval, LoadBalancer cache) after deregistration; the 503 was the intended
safe behaviour. The script's recovery check only waited on the payment-service path; it now waits for both the
gateway and payment-service paths and confirms stability.

### Phase 3 dependencies (all resolved in Phase 3)

- No production path sets a payment to SUCCEEDED or a refund to a final state; this requires the ledger
  confirmation saga. Refund success is tested with controlled fixtures only.
- Ledger postings are invoked only from tests until Kafka consumers exist.
- `SimulatedPaymentProvider.voidAuthorization` exists for compensation but is not yet called.
- A crash between the payment's two local transactions leaves a PENDING payment without authorization.

## Phase 1 — verified results (2026-12-08)

### Environment

- Host JDK: Oracle JDK 25.0.5.1 (no JDK 21 installed). The build compiles with `release 21`;
  containers run Eclipse Temurin 21.0.13.1.
- Maven is not installed globally; builds use the Maven Wrapper (3.3.4, Maven 3.9.16).
- Docker 29.9.3, Compose v5.7.1, Git 2.56.1.

### Selected versions

| Component | Version | Verification |
|---|---|---|
| Spring Boot | 4.1.3 | Maven Central |
| Spring Cloud | 2025.1.5 | start.spring.io: supports Boot >=4.0.0 <4.2.0-M1 |
| Kafka clients (Boot-managed) / broker image | 4.2.2 / `apache/kafka:4.2.2` | Boot BOM |
| Flyway (Boot-managed) | 12.4.0 | Boot BOM |
| PostgreSQL JDBC (Boot-managed) | 42.7.14 | Boot BOM |
| PostgreSQL | `postgres:17.12-alpine` | Docker Hub |
| Redis | `redis:8.4.9-alpine` | `8.4.10-alpine` is listed on Hub but has no manifest |
| Keycloak | `quay.io/keycloak/keycloak:26.8.2` | Quay |
| JDK/JRE images | `eclipse-temurin:21.0.13.1_2-{jdk,jre}-noble` | Docker Hub |
| GitHub Actions | `checkout@v7`, `setup-java@v6` | GitHub releases |

### Checks performed

- `./mvnw -B -ntp verify`: BUILD SUCCESS for all 7 modules; `DiagnosticsControllerTest` 5/5 passed.
- `docker compose config --quiet`: valid. All 6 application images built.
- `docker compose up -d`: all 10 containers reached `healthy`.
- `scripts/verify-phase1.sh`: all checks passed.
  - Gateway and Eureka health 200.
  - Eureka registry: API-GATEWAY, MERCHANT-SERVICE, PAYMENT-SERVICE, LEDGER-SERVICE, WEBHOOK-SERVICE.
  - Tokens issued for `admin.demo` and `merchant.demo`.
  - Through the gateway: no token 401, malformed token 401, merchant `whoami` 200, merchant on admin endpoint 403,
    admin on admin endpoint 200, unrouted path 401.
- Token claims: `iss=http://localhost:8180/realms/payflow`, `aud=payflow-api`, `roles=["MERCHANT"]`.
- Tampered JWT signature through the gateway: 401.
- Direct call to merchant-service bypassing the gateway: no token 401, valid token 200; `/actuator/env` not reachable (401).
- DB isolation: `merchant_user` can connect to `merchant_db`; connecting to `payment_db` fails with
  "User does not have CONNECT privilege". Each `*_db` is owned by its own role.
- Flyway connected to each service database and created `flyway_schema_history`; Hibernate `validate` passed.
- Kafka KRaft: single controller/broker quorum (leader 1); temporary topic create → produce → consume → delete
  succeeded; `auto.create.topics.enable=false`.
- Redis rate limiter: 40 parallel requests with one token → 30 × 200, 10 × 429; buckets keyed by route + JWT subject.
- Host exposure: only gateway (127.0.0.1:8088 locally), Keycloak (127.0.0.1:8180) and Eureka (127.0.0.1:8761) are published.

### Known limitations

- (Resolved in Phase 2) No Flyway migrations existed in Phase 1.
- Keycloak runs in `start-dev` (HTTP, dev mode). The realm and DB roles are created only on first start
  of an empty volume.
- (Resolved in Phase 3) Kafka data is not persisted across container re-creation.
- Spring Security 401/403 responses are not yet RFC 9457 Problem Details (business errors are, since Phase 2).
- Spring Cloud LoadBalancer uses its default cache (warning logged); acceptable for local development.
- Gateway logs `HV000271` deprecation warnings that originate from Spring Cloud Gateway's own property classes.
- The GitHub Actions workflow and GHCR publishing have not been run yet (no remote, no commit).
- (Resolved in Phases 3–4) Observability stack, demo webhook receiver and Kafka clients were deferred to later phases.
- Phase 2: idempotency records never expire; Swagger UI is not bundled (OpenAPI JSON only); after a service
  restart, discovery can take roughly 30-70 s to converge and callers receive 503 meanwhile.
