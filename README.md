# PayFlow

**Event-driven payment processing platform** built with Java 21, Spring Boot 4, Spring Cloud, Kafka, PostgreSQL,
Redis, Keycloak and Docker Compose.

> **PayFlow is a simulated payment platform for learning and portfolio purposes — not a production financial
> system.** It uses synthetic accounts and simulated payment methods only, handles no real card or bank data,
> moves no money and makes no compliance (e.g. PCI DSS) claims.

PayFlow shows how a payment flow can stay consistent across independent services without distributed
transactions: each service owns its database, state changes and the events they cause are written in one local
transaction (transactional outbox), and a choreographed saga connects payment authorization, double-entry ledger
posting, refunds and signed merchant webhooks.

## Capabilities

- **Merchant onboarding** — admins create merchants bound to a Keycloak identity and can suspend them.
- **Payments** — idempotent creation (`Idempotency-Key`), simulated authorization (`pm_test_success` /
  `pm_test_declined`), final status `SUCCEEDED` only after the ledger has posted the payment.
- **Full refunds** — one refund per payment, guarded by a row lock and a partial unique index.
- **Double-entry ledger** — balanced, immutable journals (DB trigger blocks `UPDATE`/`DELETE`/`TRUNCATE`),
  2 % platform fee, merchant balance.
- **Webhooks** — HMAC-SHA256 signed deliveries with bounded retries to a preconfigured demo receiver.
- **Merchant isolation** — the merchant is always resolved from the verified JWT subject, never from the request.
- **Observability** — Prometheus metrics, Grafana dashboard, OpenTelemetry traces in Jaeger, ECS JSON logs.

## Technology stack

| Area | Choice |
|---|---|
| Language / runtime | Java 21 (Eclipse Temurin 21 images) |
| Framework | Spring Boot 4.1.3, Spring Cloud 2025.1.5 (Gateway WebFlux, Eureka, OpenFeign, LoadBalancer, Resilience4j) |
| Data | PostgreSQL 17 (database per service), Flyway, Spring Data JPA |
| Messaging | Apache Kafka 4.2 (KRaft), Spring Kafka |
| Security | Keycloak 26 (OAuth 2.0 / JWT), Spring Security resource servers |
| Rate limiting | Redis 8 token bucket in the gateway |
| API docs | springdoc-openapi 3.2 (OpenAPI 3.1, Swagger UI in the gateway) |
| Observability | Micrometer, Prometheus, Grafana, OpenTelemetry, Jaeger |
| Testing | JUnit 5, Testcontainers (PostgreSQL, Kafka), WireMock, REST Assured |
| Build / delivery | Maven Wrapper, Docker Compose, GitHub Actions, GitHub Container Registry |

## Services

| Service | Port | Responsibility |
|---|---|---|
| `api-gateway` | 8080 | Single public entry point: JWT validation, Redis rate limit per subject, routing, Swagger UI |
| `discovery-server` | 8761 | Eureka service registry |
| `merchant-service` | internal | Merchant records and status; resolves the caller's merchant for other services |
| `payment-service` | internal | Payments, refunds, idempotency, saga orchestration of its own state, outbox |
| `ledger-service` | internal | Double-entry journals, balances, reversal journals, outbox |
| `webhook-service` | internal | Signed webhook deliveries with retries and delivery history |
| `event-contracts` | — | Shared Kafka event records and envelope only (no business logic) |

Supporting containers: PostgreSQL, Redis, Kafka, Keycloak, a demo webhook receiver, and (optional profile)
Prometheus, Grafana and Jaeger.

## Architecture

```mermaid
flowchart LR
    client([Client]) -->|JWT| gw[api-gateway]
    client -->|token, local dev| kc[Keycloak]
    gw -->|rate limit| redis[(Redis)]
    gw --> ms[merchant-service]
    gw --> ps[payment-service]
    gw --> ls[ledger-service]
    gw --> ws[webhook-service]
    ps & ls & ws -->|"Feign: GET /internal/v1/merchants/current<br/>(caller's JWT)"| ms
    ps -->|outbox → payflow.payment-events| kafka[(Kafka)]
    kafka --> ls
    ls -->|outbox → payflow.ledger-events| kafka
    kafka --> ps
    kafka -->|final payment events| ws
    ws -->|signed POST| rcv[webhook receiver]
    gw & ms & ps & ls & ws -.->|register| eureka[discovery-server]
    ms --> mdb[(merchant_db)]
    ps --> pdb[(payment_db)]
    ls --> ldb[(ledger_db)]
    ws --> wdb[(webhook_db)]
```

- **Database per service:** one PostgreSQL container, one database and one login role per service.
- **Authentication everywhere:** the gateway *and* every service validate JWT signature, issuer, audience
  (`payflow-api`) and expiry; roles come from the token's `roles` claim.
- **Internal endpoints** (`/internal/**`) are never routed by the gateway.
- **Failure policy:** if Merchant Service is unreachable, callers return `503` — a temporary outage never marks a
  financial operation as failed.
- **Errors** are RFC 9457 Problem Details (`urn:payflow:problem:<code>`).

## Payment and refund workflow

```mermaid
sequenceDiagram
    participant C as Client
    participant P as payment-service
    participant K as Kafka
    participant L as ledger-service
    participant W as webhook-service
    C->>P: POST /api/v1/payments (Idempotency-Key)
    P->>P: one transaction: payment PENDING + idempotency record<br/>+ simulated authorization + outbox PaymentAuthorized
    P-->>C: 202 PENDING
    P->>K: PaymentAuthorized (outbox publisher)
    K->>L: PaymentAuthorized
    L->>L: balanced journal + outbox LedgerPosted
    L->>K: LedgerPosted
    K->>P: LedgerPosted
    P->>P: SUCCEEDED + outbox PaymentSucceeded
    P->>K: PaymentSucceeded
    K->>W: PaymentSucceeded
    W->>W: signed webhook delivery (retries)
```

- **Declined** (`pm_test_declined`): `FAILED` immediately (`PAYMENT_DECLINED`), nothing reaches the ledger.
- **Ledger rejection:** `LedgerRejected` → authorization voided → `FAILED` (`LEDGER_REJECTED:<reason>`) →
  `PaymentFailed` (compensation).
- **Refund:** `POST /api/v1/payments/{id}/refunds` → `RefundRequested` → reversal journal mirroring the original
  entries (fee included) → `RefundLedgerPosted` / `RefundLedgerRejected` → `RefundSucceeded` / `RefundFailed`.

Ledger example: a 1250.00 TRY payment posts debit `CLEARING` 1250.00, credit `MERCHANT_PAYABLE` 1225.00, credit
`PLATFORM_FEE_REVENUE` 25.00.

## Reliability patterns

- **Transactional outbox** (payment, ledger): events are stored in `outbox_events` in the same transaction as the
  state change; a scheduled publisher sends them in order and marks them published only after the broker ack.
- **Saga (choreography):** services react to each other's events; only a definitive `LedgerRejected` triggers
  compensation. Contradictory late events are logged, never auto-corrected.
- **At-least-once delivery + deduplication:** consumers record `processed_events` in the same transaction as the
  state change; the ledger's unique business reference makes postings idempotent. PayFlow never claims
  exactly-once.
- **Retries and dead letters:** exponential back-off; invalid events go to `-dlt` topics without retry.
- **API idempotency:** unique `(merchant, operation, key)` plus a SHA-256 fingerprint of the canonical request.
  Same key and request → original response (`Idempotent-Replayed: true`); same key, different request → `409`.
- **Money:** `BigDecimal` / `NUMERIC(19,2)`, TRY only; more than two decimals is rejected, never rounded.

Details: [docs/EVENTS.md](docs/EVENTS.md).

## Running locally

Prerequisites: Docker with Compose v2 (about 6 GB free memory), Bash (Git Bash on Windows), JDK 21+ only for
running the Maven build on the host.

```bash
bash scripts/init-env.sh              # create .env with random local secrets (optional arg: gateway host port)
docker compose up -d --build          # core stack; wait until containers are healthy
bash scripts/verify-phase2.sh         # onboards the demo merchants and checks the core flows
```

Synthetic Keycloak users in the `payflow` realm: `admin.demo` (ADMIN), `merchant.demo`, `merchant2.demo` (MERCHANT);
their passwords are generated into `.env`. Merchants are created by an admin (`POST /api/v1/merchants`);
`verify-phase2.sh` does this for both demo merchants.

```bash
source .env
TOKEN=$(curl -s -X POST "http://localhost:8180/realms/payflow/protocol/openid-connect/token" \
  -d grant_type=password -d client_id=payflow-dev-cli \
  -d username=merchant.demo --data-urlencode "password=$PAYFLOW_DEMO_MERCHANT_PASSWORD" \
  | sed -n 's/.*"access_token":"\([^"]*\)".*/\1/p')
curl -s -H "Authorization: Bearer $TOKEN" "http://localhost:${GATEWAY_HOST_PORT:-8080}/api/v1/merchants/me"
```

Stop with `docker compose down` (add `-v` to delete the database and Kafka volumes).

## API documentation

Swagger UI: **http://localhost:8080/swagger-ui.html** (use your `GATEWAY_HOST_PORT` if you changed it). Select a
service in the top bar, click **Authorize** and paste an access token; "Try it out" calls go through the gateway.
Raw OpenAPI documents: `/api-docs/{merchant,payment,ledger,webhook}-service`.

| Method & path | Role |
|---|---|
| `POST /api/v1/merchants`, `GET /api/v1/merchants`, `PATCH /api/v1/merchants/{id}/status` | ADMIN |
| `GET /api/v1/merchants/me` | MERCHANT |
| `POST /api/v1/payments`, `GET /api/v1/payments`, `GET /api/v1/payments/{id}` | MERCHANT |
| `POST /api/v1/payments/{id}/refunds`, `GET /api/v1/refunds/{id}` | MERCHANT |
| `GET /api/v1/ledger/entries`, `GET /api/v1/ledger/balance` | MERCHANT |
| `GET /api/v1/webhooks/deliveries` | MERCHANT |

## Monitoring

```bash
docker compose --profile monitoring up -d --build
```

Grafana http://localhost:3000 (provisioned *PayFlow overview* dashboard, anonymous read-only), Prometheus
http://localhost:9090, Jaeger http://localhost:16686. A payment is one trace across gateway, services, outbox,
Kafka and webhook delivery. See [docs/OBSERVABILITY.md](docs/OBSERVABILITY.md).

## Tests

```bash
./mvnw -B verify                 # unit + Testcontainers integration tests (needs Docker, not the Compose stack)
bash scripts/run-e2e-tests.sh    # REST Assured end-to-end tests (-Pe2e) against the running Compose stack
bash scripts/verify-phase1.sh    # health, discovery, routing, JWT checks
bash scripts/verify-phase3.sh    # saga, refunds, webhooks, injected ledger rejection, Kafka outage recovery
```

`verify-phase2.sh` restarts merchant-service and `verify-phase3.sh` re-creates Kafka to inject failures; run them
only against a local stack.

### Verified results

Recorded in [docs/PROJECT_STATUS.md](docs/PROJECT_STATUS.md):

- `./mvnw -B verify`: **89 tests, 0 failures** (merchant 14, payment 41, ledger 27, webhook 7), including
  Testcontainers integration tests for the saga, compensation, refunds, deduplication under concurrent and
  redelivered events, DLT routing, outbox recovery after a broker pause and webhook signing/retries.
- REST Assured E2E suite: **8/8 passed** (auth, payment + balanced journal, idempotent replay and key reuse,
  declined payment, cross-merchant isolation, refund + duplicate refund).
- `verify-phase3.sh`: **all 50 checks passed**, including injected ledger rejection with compensation and outbox
  recovery after a Kafka outage.
- Gateway rate limiting: 40 parallel requests with one token → 30 × 200, 10 × 429.

## CI/CD

GitHub Actions ([.github/workflows/build.yml](.github/workflows/build.yml)): Maven verification on JDK 21 with
dependency caching and Compose file validation, then a Docker image build for each of the six Spring Boot
applications. Images are pushed to GHCR as `ghcr.io/<owner>/payflow-<service>` (`latest` and `sha-<commit>` from
`main`, `<version>` from `v*` tags); pull requests build without pushing.

## Limitations

- Simulated payment methods only; no real PSP, card data, banking, fraud, KYC/AML or compliance scope.
- TRY only, full refunds only, a single preconfigured webhook destination.
- At-least-once messaging; idempotency records, published outbox rows and processed-event markers never expire.
- Local, single-node setup: Keycloak in `start-dev` over HTTP, single Kafka broker, one PostgreSQL instance,
  in-memory Jaeger, process-local business counters, no alerting. Not hardened for deployment.
- Spring Security 401/403 responses are not Problem Details.
- After a service restart, Eureka discovery can take ~30–70 s to converge; callers receive `503` meanwhile.

More: [docs/EVENTS.md](docs/EVENTS.md#known-limitations), [docs/OBSERVABILITY.md](docs/OBSERVABILITY.md#known-limitations).
