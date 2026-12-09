# PayFlow — Observability (Phase 4)

Metrics (Micrometer → Prometheus → Grafana), distributed tracing (Micrometer Tracing → OpenTelemetry → Jaeger)
and structured JSON logs. Everything is for local development; nothing is published beyond `127.0.0.1`.

## Starting the monitoring profile

```bash
docker compose --profile monitoring up -d --build   # application stack + Prometheus, Grafana, Jaeger
docker compose up -d                                 # the application stack alone still works
```

| Tool | URL (host) | Notes |
|---|---|---|
| Grafana | http://localhost:3000 | Opens the **PayFlow overview** dashboard. Anonymous read-only (Viewer); login form and basic auth are disabled, the data source and dashboard are provisioned from `infrastructure/grafana`. |
| Prometheus | http://localhost:9090 | Targets: *Status → Targets*. Config: `infrastructure/prometheus/prometheus.yml`. 7 days retention, volume `prometheus-data`. |
| Jaeger UI | http://localhost:16686 | Jaeger v2 all-in-one, in-memory storage (traces are lost on restart). OTLP receiver only on the Compose network. |

Ports can be changed with `GRAFANA_HOST_PORT`, `PROMETHEUS_HOST_PORT` and `JAEGER_UI_HOST_PORT` in `.env`.

Without the profile the services still try to export spans to `jaeger:4318` and the OpenTelemetry exporter logs
throttled warnings. Set `TRACING_EXPORT_ENABLED=false` in `.env` to switch export off.

## Management endpoints

| Application | Actuator location | Exposed endpoints |
|---|---|---|
| business services | service port (8081–8084), **Compose network only** (never published, never routed by the gateway) | `health`, `info`, `prometheus` (no token needed) |
| api-gateway | separate management port **9080**, Compose network only | `health`, `info`, `prometheus` |
| api-gateway, published port | — | only `/livez` and `/readyz`; `/actuator/**` returns 404 |

Every other actuator endpoint stays unexposed. The gateway still routes only `/api/**` and `/api-docs/*`.

## Metrics

Standard Micrometer metrics (JVM memory/GC/threads, `http_server_requests_seconds` with histogram buckets,
Kafka client, Hikari, process) plus a few business metrics. Prometheus' `up` metric is the availability signal.

| Metric (Prometheus name) | Service | Labels | Meaning |
|---|---|---|---|
| `payflow_payments_completed_total` | payment | `outcome` (succeeded/failed), `reason` (none/declined/ledger_rejected/other) | Payments that reached a final state |
| `payflow_refunds_completed_total` | payment | `outcome` | Refunds that reached a final state |
| `payflow_outbox_pending_events` | payment, ledger | — | Outbox rows not yet acknowledged by Kafka (database count at scrape time) |
| `payflow_kafka_dead_letter_published_total` | payment, ledger, webhook | `topic` (source topic), `reason` (invalid_event/retries_exhausted) | Records whose DLT publication was acknowledged |
| `payflow_webhook_attempts_total` | webhook | `outcome` (delivered/retry_scheduled/failed) | Webhook delivery attempts |

- Labels are fixed, low-cardinality values. Payment, merchant, user, event and correlation ids are never labels.
- Counters are incremented after the deciding transaction commits. They are **process-local** and reset when the
  service restarts: they show activity and trends, not financial totals (the ledger and the payment records are
  the source of truth). The outbox gauge is the exception: it is read from the database.
- `/actuator` requests (health checks, scrapes) are not observed, so they appear neither in traces nor in
  `http_server_requests_seconds`.

### Grafana dashboard "PayFlow overview"

10 panels: service availability (`up`), HTTP request rate, HTTP 5xx ratio, HTTP p95 latency, JVM heap used,
payment outcomes, refund outcomes, webhook attempts, pending outbox events, dead-letter publications.
The outcome panels show `increase()` over the selected time range. 4xx responses (401/404/409) are expected
business answers and are not counted as errors.

## Tracing

`spring-boot-starter-opentelemetry` (Micrometer Tracing with the OpenTelemetry bridge and the OTLP/HTTP exporter).
W3C `traceparent` propagation, 100 % sampling locally (`TRACING_SAMPLING_PROBABILITY`).

| Boundary | How the context travels |
|---|---|
| client → api-gateway → service | HTTP observation of Spring Cloud Gateway (WebFlux) |
| payment/ledger/webhook → merchant-service | OpenFeign with `feign-micrometer` (Feign observation capability) |
| producer → Kafka → consumer | Spring Kafka observations (`spring.kafka.template/listener.observation-enabled`), `traceparent` record header |
| request/consumer → **outbox** → scheduled publisher | the `traceparent` of the writing transaction is stored in `outbox_events.trace_parent`; the publisher sends each event inside an `outbox publish` span that continues this trace |
| webhook consumer → scheduled dispatcher | same pattern with `webhook_deliveries.trace_parent`; every attempt is a `webhook delivery` span |

The scheduled pollers themselves are not traced (`tasks.scheduled.execution` observations are disabled), and
neither are Spring Security's internal filter-chain spans.

**Trace id vs. correlation id:** the trace id identifies one technical trace. The business correlation id
(payment id for the payment saga, refund id for the refund saga) stays in the event envelope; consumers add it to
the log MDC (`correlationId`) and to their span as tag `payflow.correlation_id`.

### Inspecting a payment trace

1. Create a payment through the gateway (or run `scripts/run-e2e-tests.sh`).
2. Jaeger UI → *Search* → Service `payment-service`, Tags `payflow.correlation_id=<payment id>` → *Find Traces*;
   or Service `api-gateway`, Operation `http post`.
3. The payment saga is one trace: gateway → payment-service → (Feign) merchant-service → `outbox publish` →
   `payflow.payment-events send` → ledger-service `process` → `outbox publish` → `payflow.ledger-events send` →
   payment-service `process` → `outbox publish` → webhook-service `process` → `webhook delivery`.
   A refund is a second trace that starts with `POST /api/v1/payments/{id}/refunds`.

The trace id of every outbox event is also in the database: `select event_type, trace_parent from outbox_events`.

## Structured logging

In Compose every Spring application logs JSON lines in Elastic Common Schema (`LOGGING_STRUCTURED_FORMAT_CONSOLE=ecs`):
`@timestamp`, `log.level`, `log.logger`, `service.name`, `message`, `traceId`, `spanId` (when a span is active) and
`correlationId` (while a Kafka event is handled). Local runs outside Compose and tests keep the plain console format
(which also shows `[traceId-spanId]`).

```bash
docker compose logs payment-service --no-log-prefix | grep '"correlationId":"<payment id>"'
```

No token, `Authorization` header, credential, signing secret or request body is logged. The E2E suite blacklists
the `Authorization` header in REST Assured logs.

## End-to-end tests (REST Assured)

Module `e2e-tests`, compiled by every build but executed only with the `e2e` profile, against the running stack:

```bash
bash scripts/run-e2e-tests.sh        # reads ports and demo passwords from .env
```

Preconditions: stack running, demo merchants onboarded (`scripts/verify-phase2.sh` once). Each test creates new
synthetic payments with fresh idempotency keys and polls asynchronous state for at most 60 s.

## Known limitations

- Business counters are process-local and reset on restart; there are no alerting rules.
- Jaeger uses in-memory storage; traces disappear when the container restarts.
- The webhook POST to the demo receiver carries no trace headers (the receiver is not instrumented); the
  delivery attempt is visible as the `webhook delivery` span.
- JDBC calls are not traced; the database time is part of the surrounding spans.
- Events written before Phase 4 (and the SQL-injected test event of `verify-phase3.sh`) have no stored trace
  context; they are published in a new trace.
- The discovery server is not scraped and not traced.
- Sampling is 100 % for local development; a real deployment would lower it.
- The gateway's own Eureka heartbeats and Redis connection setup still create a few small root traces per minute.
- Dashboard counters use `increase()`, which Prometheus extrapolates: a range value can be fractional
  (e.g. 8.14 for 8 payments).
- Traces of the regular stack are verified manually in Jaeger (below); CI only checks the outbox → Kafka
  `traceparent` hand-over (`PaymentSagaIntegrationTest`).
