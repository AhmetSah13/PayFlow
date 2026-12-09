# PayFlow — Events, Saga and Delivery Guarantees (Phase 3)

## Topics

| Topic | Producer | Consumer groups | Events |
|---|---|---|---|
| `payflow.payment-events` | payment-service (outbox) | `ledger-service`, `webhook-service` | PaymentAuthorized, PaymentSucceeded, PaymentFailed, RefundRequested, RefundSucceeded, RefundFailed |
| `payflow.ledger-events` | ledger-service (outbox) | `payment-service` | LedgerPosted, LedgerRejected, RefundLedgerPosted, RefundLedgerRejected |
| `payflow.payment-events-dlt` | error handlers of ledger/webhook consumers | — (manual inspection) | original record + `kafka_dlt-*` headers |
| `payflow.ledger-events-dlt` | error handler of the payment consumer | — (manual inspection) | original record + `kafka_dlt-*` headers |

- **Topic creation:** Every topic has 3 partitions. They are created explicitly by `NewTopic` beans because broker auto-creation is disabled. The replication factor comes from `KAFKA_REPLICATION_FACTOR` and defaults to 1 for the single local broker.
- **Keys and ordering:** The message key is always the **payment id**, so all events of one payment and its refund share a partition. Order is guaranteed only within one partition of one topic. Consumers never assume order across topics: every state change is guarded by the current state.
- **Consumers:** New consumer groups start from `earliest`. Auto-commit is off, and offsets are committed after successful processing or after a successful DLT publish.
- **Message format:** Messages are JSON strings. There is no schema registry. Contracts are the records in `event-contracts`.

## Envelope (schema version 1)

```json
{"eventId":"…","eventType":"PaymentAuthorized","schemaVersion":1,"aggregateId":"<paymentId|refundId>",
 "merchantId":"…","correlationId":"<paymentId|refundId>","occurredAt":"2026-12-09T10:00:00Z",
 "payload":{"paymentId":"…","amount":1250.00,"currency":"TRY"}}
```

- `eventId` is assigned once, when the event is written to the outbox, and is reused on every re-send.
- `aggregateId` is the payment id for payment and ledger-payment events, and the refund id for refund events.
- `correlationId` is the payment id for the payment saga and the refund id for the refund saga. Ledger copies it.
- `merchantId` always comes from the server-side record and is never taken from client input.
- **Validation:** Consumers reject the message as invalid in any of these cases:
  - the schema version is unknown;
  - a field is missing;
  - the key does not match the payload's payment id;
  - the aggregate id does not match the payload;
  - the merchant does not own the payment or refund;
  - the amount or currency does not match.
- **Unrelated event types:** A consumer skips event types it does not handle (e.g. the ledger ignores `PaymentSucceeded`).

## Payment saga

```mermaid
sequenceDiagram
    participant C as Client
    participant P as payment-service
    participant L as ledger-service
    participant W as webhook-service
    participant R as webhook-receiver
    C->>P: POST /payments (Idempotency-Key)
    Note over P: 1 local tx: PENDING payment + idempotency record<br/>+ simulated authorization + outbox event
    P-->>C: 202 PENDING
    alt authorized
        P->>L: PaymentAuthorized
        Note over L: 1 local tx: processed marker + balanced journal + outbox
        alt posted
            L->>P: LedgerPosted
            Note over P: 1 local tx: marker + PENDING→SUCCEEDED + outbox
            P->>W: PaymentSucceeded
        else definitive business rejection
            L->>P: LedgerRejected(reason)
            Note over P: compensation: void authorization,<br/>PENDING→FAILED (LEDGER_REJECTED:reason)
            P->>W: PaymentFailed
        end
    else declined
        Note over P: FAILED (PAYMENT_DECLINED) in the same tx
        P->>W: PaymentFailed
    end
    Note over W: delivery record (unique event+destination)
    W->>R: signed POST, retries with back-off
```

- **No crash window:** Payment creation is a single local transaction. The Phase 2 gap between creating a payment and authorizing it no longer exists.
- **When compensation runs:** Compensation is triggered **only** by `LedgerRejected`, which is a definitive business rejection where nothing was posted. A delayed, lost or dead-lettered message never fails a payment: it stays `PENDING`.
- **Rejection reasons:** `INVALID_AMOUNT` and `UNSUPPORTED_CURRENCY` for payments; `ORIGINAL_JOURNAL_NOT_FOUND`, `MERCHANT_MISMATCH`, `AMOUNT_MISMATCH` and `ALREADY_REVERSED` for refunds.
- **Conflicting duplicates:** A conflicting duplicate means a journal already exists with other values. It is treated as an invalid message and dead-lettered, never as a rejection, because a rejection would compensate a payment that is already posted.
- **Rejections commit with the outcome event:** The ledger raises every rejection before writing anything. If the transaction has nevertheless been marked rollback-only, the handler throws a retryable error, so a rejection event is never silently lost.
- **Contradictions are not auto-corrected:** Examples are `LedgerPosted` arriving for a `FAILED` payment, or `LedgerRejected` for a `SUCCEEDED` one. They are logged as `CONTRADICTION` and the state is left unchanged.
- **Demonstrating a rejection:** Valid API requests never produce a ledger rejection, and there is deliberately no endpoint to force one. It is demonstrated in two places:
  - Isolated tests: `LedgerEventsIntegrationTest` sends a 3-decimal amount; `PaymentSagaIntegrationTest` injects a `LedgerRejected`.
  - End to end: `verify-phase3.sh` inserts one synthetic authorized payment with such an event.

## Refund saga

1. **Request:** `POST /payments/{id}/refunds` runs in one local transaction: a row lock on the payment, an eligibility check, the PENDING refund, the idempotency record and the outbox `RefundRequested`.
2. **Ledger:** It creates the reversal journal: every original entry is mirrored, including the fee, and the original journal is never modified. The outcome is `RefundLedgerPosted`, or `RefundLedgerRejected(reason)`.
3. **Payment Service:** It moves the refund from PENDING to SUCCEEDED or FAILED, then publishes `RefundSucceeded` or `RefundFailed`, which become webhooks.
4. **No double refund:** Three layers prevent it:
   - the payment row lock;
   - a partial unique index allowing one PENDING/SUCCEEDED refund per payment;
   - in the ledger, the unique `business_reference` `REFUND:<id>` plus the unique `reversed_journal_id`.

## Reliability mechanisms

**Transactional outbox** (payment-service and ledger-service, table `outbox_events`):

- The event is written in the same local transaction as the business change.
- A scheduled publisher (every 500 ms, batches of 50) reads unpublished rows in `sequence_number` order using `FOR UPDATE SKIP LOCKED`.
- Each send waits for the broker acknowledgement (`acks=all`, idempotent producer), and only then is `published_at` set.
- At the first failure the batch stops, so a later event of the same payment cannot overtake an earlier one.
- Pending rows are retried on every run, including after a restart or a broker outage.

**Consumer deduplication** (table `processed_events`):

- The first statement of every handler transaction is `INSERT … ON CONFLICT (event_id) DO NOTHING`.
- A repeated event inserts nothing and changes nothing.
- When two copies arrive concurrently, the second blocks on the primary key until the first commits.
- The webhook service uses the unique `(event_id, destination)` of `webhook_deliveries` as its marker.
- Business constraints remain the second line of defence:
  - the unique journal `business_reference`;
  - one PAYMENT journal per payment;
  - one reversal per journal;
  - the refund partial index;
  - the payment state guards.

**Retry and dead letter** (`DefaultErrorHandler` + `DeadLetterPublishingRecoverer`):

- **Temporary errors** (database, timeouts, lock conflicts) are retried in place with exponential back-off. The defaults are 1 s ×2 up to 10 s, with 5 retries (`KAFKA_RETRY_*`). After that the record goes to the DLT.
- **Invalid messages** (`InvalidEventException`: malformed JSON, unknown schema version, inconsistent identifiers) go to the DLT immediately.
- **DLT publish failures:** The recoverer waits for the DLT acknowledgement. If publishing to the DLT fails, the original record is **not** committed and is redelivered.
- **Business rejections** are not errors: they become `LedgerRejected` / `RefundLedgerRejected` events.

**Webhook delivery** (webhook-service):

- One persistent delivery per event and destination.
- A scheduled dispatcher (every 1 s) works on due rows under a row lock (`SKIP LOCKED`).
- The body is stored once, so every retry sends identical bytes with a fresh timestamp and signature.
- Retries are bounded (`WEBHOOK_MAX_ATTEMPTS`, default 5, exponential back-off from 2 s, capped at 1 min). When they are exhausted the delivery is `FAILED`.
- Pending deliveries resume after a restart.
- The signing secret comes from `WEBHOOK_SIGNING_SECRET` (`.env`, at least 32 characters) and is never logged.

## Known limitations

- **Delivery semantics:** at-least-once only. A crash between the broker acknowledgement and the `published_at` commit re-sends an event with the same id, and consumers deduplicate it. There is no exactly-once claim across Kafka and PostgreSQL.
- **Single instances:** one outbox publisher and one webhook dispatcher per service are assumed. `SKIP LOCKED` prevents concurrent double-sends, but with several instances the publication order is no longer guaranteed. Under concurrent commits, the identity `sequence_number` order can also differ slightly from commit order across different payments; this does not affect the per-payment order the saga relies on.
- **Dead-lettered messages:** they are not replayed automatically, and there is no replay tool. The affected payment or refund stays `PENDING` until an operator re-publishes the record (for example with `kafka-console-producer`). An exhausted webhook stays `FAILED`.
- **No cleanup or expiry:** published outbox rows, processed-event markers and idempotency records are never cleaned up.
- **Webhook ordering and receiver state:** webhook delivery order is not guaranteed. The demo receiver keeps its deduplication state in memory, and every merchant shares the single preconfigured destination.
- **Contradictory outcomes:** they are logged, not alerted. Alerting belongs to Phase 4.
- **Pre-Phase-3 records:** payments created before Phase 3 that are still `PENDING` have no outbox event. They are intentionally **not** replayed or completed, so no unintended journals are created for historical test operations. `verify-phase3.sh` reports their count.
