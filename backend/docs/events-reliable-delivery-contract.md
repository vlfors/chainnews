# Reliable event delivery contract

## Scope

Day 13 completes the reliability boundary between a committed `Article` and
the next pipeline stage. PostgreSQL is authoritative; Kafka transports work.

```text
Article + news.received outbox row
            │ one PostgreSQL transaction
            ▼
       committed PENDING
            │ lease + Kafka send
            ▼
        PUBLISHED
```

The implementation provides **at-least-once delivery**. It deliberately does
not claim end-to-end exactly-once processing.

## Architecture and class responsibilities

The diagram deliberately separates persisted **statuses** from application
**actions** and the Kafka **response**:

```mermaid
flowchart LR
    IA["IngestArticle"]
    ARTICLE[("articles")]
    OUTBOX[("outbox_events")]
    JTO["JdbcTransactionalOutbox"]
    KOP["KafkaOutboxPublisher"]
    KAFKA[("Kafka: news.received")]
    METRICS["OutboxMetrics"]
    SECURITY["OutboxSecurityConfiguration"]
    CTRL["OutboxOperationsController"]
    REQUEUE["RequeueDeadOutboxEvent"]
    OPERATOR["Authenticated operator"]

    IA -->|"action: save Article"| ARTICLE
    IA -->|"action: publish(NewsReceived)"| JTO
    JTO -->|"status: PENDING"| OUTBOX

    KOP -->|"action: claim batch"| JTO
    JTO -->|"status: IN_PROGRESS + lease"| OUTBOX
    KOP -->|"action: renew lease before each send"| JTO
    KOP -->|"action: send message"| KAFKA
    KAFKA -->|"response: ACK or error"| KOP
    KOP -->|"action: markPublished / markFailed"| JTO
    JTO -->|"status: PUBLISHED / PENDING / DEAD"| OUTBOX
    KOP -->|"record counters, gauge and latency"| METRICS

    OPERATOR -->|"POST + role OUTBOX_OPERATOR"| SECURITY
    SECURITY -->|"authorized request"| CTRL
    CTRL -->|"exact eventId"| REQUEUE
    REQUEUE -->|"DEAD requeue port"| JTO
    JTO -->|"status: DEAD to PENDING"| OUTBOX
```

The consumer-side contract is separate from producer delivery:

```mermaid
flowchart LR
    KAFKA[("Kafka: news.received")]
    LISTENER["Kafka listener — Day 14"]
    PROCESSOR["IdempotentEventProcessor"]
    STORE["JdbcProcessedEventStore"]
    INBOX[("consumer_inbox")]
    EFFECT[("consumer business tables")]

    KAFKA -->|"delivery, possibly repeated"| LISTENER
    LISTENER -->|"ConsumedEvent + side effect"| PROCESSOR
    PROCESSOR -->|"claim eventId"| STORE
    STORE -->|"INSERT ON CONFLICT DO NOTHING"| INBOX
    PROCESSOR -->|"same PostgreSQL transaction"| EFFECT
```

`Kafka listener` is shown only as the future caller. Day 13 implements the
idempotency contract, but does not yet implement event extraction or a Kafka
consumer listener.

### Statuses, actions, and responses

| Kind | Examples | Meaning |
|---|---|---|
| PostgreSQL status | `PENDING`, `IN_PROGRESS`, `PUBLISHED`, `DEAD` | Persisted state of an `outbox_events` row. |
| Application action | `claim`, `send`, `markPublished`, `markFailed`, `requeue` | Code currently being executed. |
| Kafka response | ACK or send error | Result returned by Kafka; it is not an outbox status. |
| Domain message | `NewsReceived` | Versioned data sent to the next pipeline stage. |

### Producer, observability, and operations classes

| Class | Type | Responsibility and reason |
|---|---|---|
| `IngestArticle` | Application use case | Saves one article and records `NewsReceived` in the same PostgreSQL transaction. Reports an ingested article only after creating the outbox record. |
| `IngestionTelemetry` | Application port | Keeps the ingestion use case independent of Micrometer. |
| `MicrometerIngestionTelemetry` | Observability adapter | Increments `articles_ingested_total` in `afterCommit`, preventing rolled-back articles from inflating the metric. |
| `JdbcTransactionalOutbox` | PostgreSQL adapter | Inserts PENDING records, claims batches, renews leases, records success or failure, counts pending rows, and performs audited DEAD requeue. Every mutation after claim requires the current `lock_token`. |
| `ClaimedOutboxEvent` | Internal record | Carries the payload, lease token, attempt number, and `queuedAt`: creation time for a normal event or the latest requeue time for a requeued event. |
| `KafkaOutboxPublisher` | Scheduled adapter | Claims committed rows, renews each event lease immediately before send, waits for Kafka ACK, and only then records PUBLISHED. Kafka send errors use `markFailed`; post-ACK database errors leave the row IN_PROGRESS for lease recovery. |
| `OutboxMetrics` | Observability component | Owns published, failed, dead, lease-lost, pending, and publication-latency Micrometer instruments. |
| `OutboxProperties` | Typed configuration | Validates topic, batch size, lease, retry, attempt, timeout, and requeue settings, including `lock-duration > send-timeout`. |
| `OutboxConfiguration` | Spring configuration | Enables scheduling and binds `OutboxProperties`. |
| `DeadOutboxEventStore` | Application port | Defines the storage operation required to return one exact DEAD event to processing. |
| `RequeueDeadOutboxEvent` | Application use case | Coordinates requeue without putting SQL or HTTP concerns in application logic. |
| `OutboxRequeueResult` | Result enum | Distinguishes `REQUEUED`, `NOT_FOUND`, and `NOT_DEAD` without ambiguous booleans. |
| `OutboxOperationsController` | HTTP adapter | Exposes the requeue use case as `POST /api/v1/admin/outbox-events/{eventId}/requeue`. The bean, and therefore the route, exists only when requeue is enabled. |
| `OutboxSecurityConfiguration` | Security adapter | Requires HTTP Basic authentication and role `OUTBOX_OPERATOR` for the enabled requeue route while leaving existing non-admin routes unchanged. |

### Consumer idempotency classes

| Class | Type | Responsibility and reason |
|---|---|---|
| `ConsumedEvent` | Application record | Identifies one delivery by `consumerName`, `eventId`, and `eventType`. |
| `ProcessedEventStore` | Application port | Defines an atomic attempt to claim an event for one consumer. |
| `JdbcProcessedEventStore` | PostgreSQL adapter | Uses `INSERT ... ON CONFLICT DO NOTHING` against `consumer_inbox` to reject duplicate deliveries. |
| `IdempotentEventProcessor` | Application service | Places the inbox claim and local consumer side effect in one PostgreSQL transaction; an exception rolls both back. |

### Why `OutboxOperationsController` exists

The controller is not part of normal event delivery. It is an operational
entry point for an operator who has fixed the cause of a DEAD event and wants
to retry that exact `eventId`.

```text
HTTP request
  -> OutboxOperationsController
  -> RequeueDeadOutboxEvent
  -> DeadOutboxEventStore
  -> JdbcTransactionalOutbox.requeue
  -> status DEAD becomes PENDING
```

It is disabled by default through `CHAINNEWS_OUTBOX_REQUEUE_ENABLED=false`.
When disabled, Spring does not register the controller and the path behaves as
an unmapped route (`404`). When enabled, Spring Security requires an
authenticated principal with role `OUTBOX_OPERATOR`.

## Producer guarantees

- A new canonical article and its `news.received` row commit atomically.
- A duplicate article delivery does not create another `news.received` event.
- An outbox row is marked `PUBLISHED` only after Kafka acknowledges the send.
- A publisher crash or an expired lease makes the row claimable again.
- Before every Kafka send, the publisher renews that event's lease using its
  `lock_token`. If ownership was already lost, the send is skipped. The
  configured lease must be longer than the Kafka send timeout.
- Failed sends use bounded retries and end in `DEAD` after the configured
  attempt limit.
- `articleId` is the Kafka key. Records for the same article therefore share a
  partition; there is no ordering guarantee between different articles.
- A duplicate is possible when Kafka accepts a record but PostgreSQL does not
  persist the `PUBLISHED` transition. The duplicate keeps the same `eventId`.

Kafka partition order is transport order, not a universal domain clock. If
future versions publish multiple event types for one article from several
application instances, explicit aggregate sequence numbers will be required
to reconstruct database creation order.

## Consumer idempotency contract

`IdempotentEventProcessor` and `consumer_inbox` define the contract for the
future `news.received` consumer:

```text
BEGIN
  INSERT (consumerName, eventId) ON CONFLICT DO NOTHING
  if inserted:
      apply PostgreSQL side effect
COMMIT
acknowledge Kafka offset
```

The primary key is `(consumer_name, event_id)`, so different consumers may
process one event independently. A repeated delivery to the same consumer
does not execute its side effect again. If the handler fails, both the inbox
claim and local database changes roll back, allowing Kafka to retry.

This contract covers local PostgreSQL side effects in the same transaction.
Calling an external non-transactional API needs its own idempotency key or a
second outbox; the inbox alone cannot make an arbitrary remote operation
exactly once.

## DEAD requeue

Requeue is disabled by default:

```bash
export CHAINNEWS_OUTBOX_REQUEUE_ENABLED=true
export SPRING_SECURITY_USER_NAME=outbox-operator
export SPRING_SECURITY_USER_PASSWORD='replace-with-a-secret'
export SPRING_SECURITY_USER_ROLES=OUTBOX_OPERATOR
```

The operation accepts one exact event ID and only transitions `DEAD` to
`PENDING`:

```bash
curl --fail-with-body \
  --user "$SPRING_SECURITY_USER_NAME:$SPRING_SECURITY_USER_PASSWORD" \
  -X POST \
  http://localhost:8080/api/v1/admin/outbox-events/{eventId}/requeue
```

Responses:

| HTTP | Result | Meaning |
|---:|---|---|
| `202` | `REQUEUED` | The DEAD event was reset to PENDING. |
| `401` | _(empty/standard security body)_ | Authentication was not supplied or was invalid. |
| `403` | _(empty/standard security body)_ | The authenticated principal does not have `OUTBOX_OPERATOR`. |
| `404` | `NOT_FOUND` | The exact event ID does not exist. |
| `404` | _(standard error body)_ | The feature flag is off, so the controller and route are not registered. |
| `409` | `EVENT_NOT_DEAD` | Requeue was refused for a non-DEAD event. |

Successful requeue resets `attempt_count`, increments `requeue_count`, and
sets `last_requeued_at`. `last_error` is retained as audit evidence. The
feature flag and role check solve different problems: the flag controls whether
the capability exists, while authentication controls who may call it. HTTP
Basic must be used only over TLS; production credentials should come from the
deployment secret store, and network access should still be restricted.

## Metrics

Micrometer exports the following Prometheus series:

| Prometheus metric | Meaning |
|---|---|
| `articles_ingested_total` | Newly committed canonical articles. |
| `outbox_events_published_total` | Events confirmed by Kafka and marked PUBLISHED. |
| `outbox_events_failed_total` | Failed publication attempts (Kafka send errors or timeouts). |
| `outbox_events_dead_total` | Events transitioned to DEAD. |
| `outbox_lease_lost_total` | Lease ownership losses detected either before send (the send is skipped) or after Kafka ACK while marking PUBLISHED (redelivery remains possible). |
| `outbox_events_pending` | PENDING rows sampled after each publisher cycle. |
| `outbox_publish_latency_seconds_*` | Time from outbox creation (or the last requeue) to confirmed publication. |

`articles_ingested_total` increments in an `afterCommit` callback, so an
outbox-related transaction rollback does not inflate the counter.

## Verified failure window

The fast test suite explicitly simulates this sequence:

```text
Kafka ACK
  → markPublished returns false (lease ownership was lost)
  → lease is later reclaimed
  → same eventId is sent again
  → inbox executes the consumer side effect once
```

It also proves that a stale publisher cannot send another owner's event:

```text
claim event
  → renewLease returns false because lock_token no longer owns the row
  → Kafka send is not called
  → outbox_lease_lost_total increments
```

It also separates a post-ACK PostgreSQL exception from a Kafka send failure:

```text
Kafka ACK
  → markPublished throws a database exception
  → markFailed is not called
  → the row remains IN_PROGRESS
  → the current batch stops
  → the row becomes claimable after its lease expires
```

Current verification result (2026-10-12):

- `./gradlew test`: 85 tests, 0 failures;
- `./gradlew integrationTest`: 17 Testcontainers tests, 0 failures.

The integration suite validates Flyway V2, PostgreSQL transaction rollback,
audited DEAD requeue, Kafka publication, Neo4j connectivity, and the existing
ingestion persistence constraints. The requeue scenario checks the exact
event's `last_requeued_at` and `published_at`, plus the timer count and total,
instead of relying only on a process-global maximum.

## Storage retention and cleanup (REL-15, 2026-11-09)

Implemented by `OutboxRetention` (ingestion) and `ProcessedEventRetention` (events), configured under
`chainnews.ingestion.outbox.retention.*` and `chainnews.events.inbox-retention.*`; V39 adds partial indexes.

- [x] Separate retention periods: PUBLISHED `P14D` (by `published_at`), DEAD `P90D` (by `created_at`),
  processed consumer keys `P30D` (by `processed_at`).
- [x] `PENDING` and `IN_PROGRESS` rows are never deleted; DEAD rows have the longer retention.
- [x] `consumer_inbox` horizon is configurable; keep it above Kafka topic retention plus retry/requeue windows.
- [x] Bounded batches (`batch-size`, `max-batches-per-run`) with `FOR UPDATE SKIP LOCKED`, so concurrent
  instances neither block nor double-delete.
- [x] Configuration for interval, retention periods, batch size and per-run limit.
- [x] Metrics: `outbox.retention.deleted{status}`, `outbox.retention.failures`, `outbox.retention.duration`,
  `consumer.inbox.retention.deleted|failures|duration`. Oldest-retained-row age is not exported.
- [x] `RetentionPersistenceIT` proves only expired terminal rows are removed and deduplication holds inside
  the window.
- [x] Ledger rows are preserved: aggregate types `ARTICLE_EXTRACTION` and `EVENT_MENTION` are read by the
  events module as an "already queued" check (`NOT EXISTS` on `outbox_events`), so they are never deleted
  (`preserved-aggregate-types`). Moving that ledger into events-owned tables would allow cleaning them too.
- [ ] Re-evaluate time partitioning if table volume justifies it. Current primary keys do not include
  `published_at` or `processed_at`, so partitioning needs an explicit uniqueness design.
