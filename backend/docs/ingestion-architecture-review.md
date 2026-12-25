# News ingestion architecture review

> Working tree snapshot from 2026-10-09 on `master`, with uncommitted changes
> on top of `c29f3c6`. This review covers GNews, Google News RSS, publisher
> enrichment, extended article identity, raw payload storage, and the
> transactional outbox.

## 1. Review summary

The ingestion module follows the hexagonal (ports and adapters) architecture
within a Spring Modulith modular monolith. The primary flow for ingesting
news from external sources is in place.

```text
REST / cron
  -> FetchNews
  -> GNews API | Google News RSS
  -> publisher HTML enrichment
  -> identity resolution + PostgreSQL
  -> transactional outbox
  -> Kafka news.received
```

The implementation has several strengths.

- Two interchangeable adapters implement the `NewsSource` port.
- Incremental retrieval uses overlapping windows and checkpoints that record
  partial progress.
- Typed failures distinguish retryable and permanent errors. Retry state
  persists across runs.
- An explicit provenance model tracks URLs and provider identities.
- GZIP-compressed raw payloads support replay and auditing.
- HTTP fetches enforce SSRF protections, body size limits, and a redirect policy.
- The article, delivery, payload, and outbox entry are written atomically.
- Each `news.received` event carries an `eventId`, `correlationId`,
  `causationId`, timestamp, and `schemaVersion`.
- Spring Modulith and ArchUnit verify module boundaries.

As of 2026-11-09, provider ingestion is complete for the MVP. The manual
`POST /api/v1/articles` endpoint and the `articles.ingested` metric are in
place. REL-17 closed the P1 risks in section 7. REL-18 resolved the P2 and
P3 issues or recorded them as accepted limitations. See the status table
dated 2026-11-09 in section 7.

## 2. Technology stack

| Area | Technology | Usage |
|---|---|---|
| Language and runtime | Java 25 | Records, sealed data contracts, `java.time`, `java.net`, SHA-256, GZIP |
| Framework | Spring Boot 4.1.1 | DI, configuration properties, web, scheduling, transactions |
| Modularity | Spring Modulith 2.1.1 | Explicit `ingestion` module and architecture tests |
| REST API and client | Spring MVC, `RestClient` | Inbound endpoint and HTTP calls to GNews, Google, and publishers |
| Google HTTP transport | JDK `HttpClient` | Connection timeout with transport-level redirects disabled |
| GNews HTTP transport | `SimpleClientHttpRequestFactory` | Connection and read timeouts for the GNews REST API |
| RSS | ROME 2.1.0 | Google News RSS parsing |
| HTML | Jsoup 1.23.2 | Text, language, and same-host canonical URL extraction |
| JSON | Jackson (`tools.jackson`) | GNews DTOs, raw JSON, outbox payloads |
| Persistence | Spring JDBC `JdbcClient` | All PostgreSQL adapters |
| Database | PostgreSQL 17 | Articles, audit records, identities, retry state, outbox |
| Migrations | Flyway | Single baseline migration `V1__create_ingestion_schema.sql` |
| Messaging | Spring Kafka / Kafka 4.1 | Publication of `news.received` from the outbox |
| Observability | SLF4J, MDC, Actuator, Micrometer/Prometheus | Structured context, health and generic metrics endpoints |
| Tests | JUnit 5, AssertJ, Mockito, MockMvc | Unit and component tests |
| Integration tests | Testcontainers 2.0.5 | PostgreSQL, Kafka, and Neo4j compatibility suite |
| Architecture tests | ArchUnit 1.4.2, Spring Modulith Test | Layer dependencies and module boundaries |

The backend connects to Neo4j. The `ingestion` module has no dependency on it.

## 3. Module structure

```text
ingestion/
├── package-info.java                 Spring Modulith module descriptor
└── internal/
    ├── domain/                       framework-free Article/query/identity rules
    ├── application/                  use cases, orchestration, exceptions
    │   ├── event/                    news.received contract
    │   ├── port/                     inbound/outbound contracts and DTO
    │   └── source/                   source definitions and schedules
    └── adapter/
        ├── web/                      Spring MVC input
        ├── scheduling/               cron input
        ├── configuration/            YAML/properties and shared beans
        ├── gnews/                    GNews REST API
        ├── google/                   Google News RSS + URL decoder
        ├── http/                     shared guarded HTTP fetcher
        ├── publisher/                publisher HTML enrichment
        ├── persistence/              PostgreSQL/Spring JDBC
        └── outbox/                   PostgreSQL outbox -> Kafka
```

The `domain` layer is independent of Spring. The `application` layer depends
only on ports and domain types. Adapters handle HTTP, JDBC, Kafka, RSS, and HTML.

## 4. Classes and technologies

### 4.1. Inbound adapters

| Class | Responsibility | Technologies |
|---|---|---|
| `NewsIngestionController` | Handles `POST /api/v1/ingestion/{sourceCode}`, builds a `NewsQuery`, and calls `FetchNews` | Spring MVC, Java records |
| `NewsIngestionExceptionHandler` | Maps errors to RFC 9457 `ProblemDetail` responses with status 400, 404, 409, or 502 | Spring MVC `@RestControllerAdvice`, HTTP Problem Details |
| `ScheduledNewsIngestion` | Registers one cron job per source at startup, processes its `queries` sequentially, isolates failures by topic, and cancels tasks at shutdown | Spring Boot `ApplicationRunner`, Spring `TaskScheduler`, `CronTrigger`, SLF4J |
| `NewsIngestionSchedulingConfiguration` | Creates the two-thread `news-ingestion-*` scheduler | Spring `ThreadPoolTaskScheduler`, Java concurrency |

### 4.2. Application layer

| Class | Responsibility | Technologies |
|---|---|---|
| `FetchNews` | Checks availability and runtime switches, manages windows and checkpoints, fetches and enriches articles, tracks retries, records audits, and returns results | Spring `@Service`, SLF4J/MDC, Java `Clock`, `ConcurrentHashMap` |
| `IngestArticle` | Saves the article in a transaction and publishes `NewsReceived` only for a new article | Spring `@Service`, `@Transactional`, Java UUID/Clock |
| `ArticleIdentityResolver` | Resolves matching identities in priority order and rejects conflicts | Java collections/records, Spring `@Component` |
| `NewsSourceRegistry` | Builds the `NewsSourceType -> NewsSource` mapping and rejects duplicate adapters for the same type | Spring DI, Java `EnumMap` |
| `FetchNewsResult` | Counts discovered, stored, duplicate, and failed articles | Java record |
| `NewsReceived` | Defines the versioned `news.received` domain event contract | Java record, UUID, `Instant` |
| `ArticleContentEnrichmentException` | Reports a typed publisher enrichment failure | Java exception, `NewsFetchFailureType` |
| `ArticleIdentityConflictException` | Prevents silent merges of conflicting identities | Java exception |
| `UnknownNewsSourceException` | Indicates a source code missing from the configuration | Java exception |
| `NewsSourceUnavailableException` | Indicates a configured source that is unavailable in this deployment | Java exception |
| `NewsSourceDisabledException` | Indicates that the PostgreSQL runtime switch is off | Java exception |
| `IngestionAlreadyRunningException` | Indicates a second run for the same source in the same JVM | Java exception |

### 4.3. Ports and transport DTOs

| Type | Responsibility | Technologies |
|---|---|---|
| `NewsSource` | Fetches a `NewsFetchBatch` using a provider-specific adapter | Java interface |
| `NewsSourceCatalog` | Looks up source configuration for this deployment | Java interface |
| `NewsIngestionScheduleCatalog` | Lists enabled cron schedules | Java interface |
| `NewsSourceRepository` | Registers a source and checks its database switch | Java interface, UUID |
| `IngestionRunStore` | Tracks run lifecycle and failed deliveries | Java interface |
| `IngestionCheckpointStore` | Stores a cursor for each source and query | Java interface, `Optional<Instant>` |
| `IngestionFailureStore` | Persists retry, dead, and resolved states | Java interface |
| `ArticleStore` | Saves the article, delivery, identities, and payload atomically | Java interface |
| `ArticleContentEnricher` | Adds publisher content to the provider result | Java functional interface |
| `DomainEventPublisher` | Publishes `NewsReceived` independently of Kafka and JDBC | Java functional interface |
| `FetchedArticle` | Carries a normalized article, raw payload, and URL evidence | Java record, immutable lists |
| `NewsFetchBatch` | Contains articles, failures, and the guaranteed `completedThrough` boundary | Java record, `Instant` |
| `NewsFetchFailure` | Location, enum error type, reason, optional publication time | Java record |
| `NewsFetchFailureType` | Defines error codes and retry policy | Java enum |
| `ArticleSaveResult` / `ArticleSaveOutcome` | Identifies the article by UUID and records `STORED` or `DUPLICATE` | Java record/enum |
| `ArticleUrlIdentity` / `ArticleUrlIdentityKind` | Records verified canonical, final, or provider URL evidence | Java record/enum, URI |
| `SourcePayload` / `SourcePayloadKind` | Contains raw publisher HTML or GNews article JSON | Java record/enum, byte array |
| `IngestionFailureDecision` | Selects `RETRY` or `DEAD` | Java enum |
| `NewsSourceException` | Reports an error at the provider or infrastructure boundary | Java exception |

### 4.4. Domain and source model

| Type | Responsibility | Technologies |
|---|---|---|
| `NewsArticle` | Provides a common article model and basic validation | Pure Java 25 record, URI, `Instant`, Locale |
| `NewsQuery` | Normalizes the query, language, and country | Pure Java record, Locale |
| `NewsFetchRequest` | Validates the time window | Pure Java record, `Instant` |
| `ArticleIdentityPolicy` | Normalizes URLs, strips `utm_*`, `gclid`, and `fbclid`, and computes SHA-256 hashes for URLs, content, and payloads | JDK URI/IDN/Normalizer/MessageDigest |
| `NewsSourceDefinition` | Code, display name, adapter type | Java record |
| `NewsSourceType` | Defines `GOOGLE_NEWS_RSS`, `GNEWS_API`, and future source types | Java enum |
| `NewsIngestionSchedule` | Stores the source, cron expression, time zone, and ordered query list | Java record, immutable `List`, `ZoneId` |

### 4.5. Configuration adapters

| Class | Responsibility | Technologies |
|---|---|---|
| `NewsSourcesProperties` | Binds `chainnews.ingestion.sources.*`, including `polling.queries` | Spring Boot `@ConfigurationProperties`, Java records/immutable lists |
| `PropertiesNewsSourceCatalog` | Builds source and schedule catalogs from YAML and environment variables, normalizing and deduplicating queries in order | Spring `@Component`, Java Stream API |
| `NewsSourcePropertiesConfiguration` | Enables source property binding | Spring `@Configuration`, `@EnableConfigurationProperties` |
| `NewsIngestionClockConfiguration` | Provides a shared `Clock.systemUTC()` | Spring `@Bean`, JDK Clock |
| `ArticleIdentityConfiguration` | Provides the `ArticleIdentityPolicy` bean | Spring `@Bean` |

Each source has three independent switches.

1. `available` controls availability in the deployment configuration.
2. `news_sources.enabled` controls availability at runtime in the database.
3. `polling.enabled` controls only scheduled runs.

One cron job per source processes the topics in `polling.queries` sequentially.
Each topic has its own checkpoint because the cursor key includes `NewsQuery`.
Article deduplication applies across topics. If another topic returns the same
article, the system records a `DUPLICATE` delivery and keeps the original
`articles` row. It does not store an association between the article and topic.

### 4.6. GNews adapter

| Class | Responsibility | Technologies |
|---|---|---|
| `GNewsApiAdapter` | Handles REST search, pagination, recursive window splitting, request budgets, pacing, retries with backoff, mapping, and raw JSON | Spring `RestClient`, Jackson, Java Clock/Duration/concurrency |
| `GNewsApiConfiguration` | Configures the base URL, headers, and connection and read timeouts | Spring `RestClient`, `SimpleClientHttpRequestFactory` |
| `GNewsApiProperties` | API key, page size, request budget, interval, retries, availability delay | Spring Boot configuration properties |
| `GNewsApiResponse`, `GNewsApiArticle`, `GNewsApiPublisher` | Represent the provider response | Jackson record binding, Java records |

The provider limits results to 1,000. The adapter splits windows recursively
to a maximum depth of 20. Defaults are 20 requests per run, a two-second
interval, and a 12-hour availability delay.

### 4.7. Google News RSS adapter

| Class | Responsibility | Technologies |
|---|---|---|
| `GoogleNewsRssAdapter` | Fetches RSS, filters entries by time window, parses them, resolves URLs in batches, and builds provider articles | ROME, Spring component, shared HTTP port |
| `GoogleNewsUrlBuilder` | Builds RSS search URLs with locale and ceid | Spring `UriComponentsBuilder` |
| `GoogleNewsUrlResolver` / `GoogleNewsUrlResolution` | Define the contract and result for decoding Google URLs | Java interface/record, URI |
| `BatchExecuteGoogleNewsUrlResolver` | Retrieves the signature and timestamp and calls the internal Google RPC `Fbv4je` | Spring `RestClient`, Jackson, regex, URL encoding |
| `GoogleNewsRestClientConfiguration` | Configures the JDK transport with automatic redirects disabled and configurable timeouts | JDK `HttpClient`, Spring `JdkClientHttpRequestFactory`/`RestClient` |
| `GoogleNewsRssProperties` | Connection and read timeouts and maximum articles per run | Spring Boot configuration properties |

The Google decoder is the most fragile component because it relies on an
undocumented internal API.

### 4.8. Shared HTTP and publisher enrichment

| Class | Responsibility | Technologies |
|---|---|---|
| `HttpFetcher` / `FetchedResource` | Define a minimal HTTP GET port and response | Java interface/record, URI, byte array |
| `RestClientHttpFetcher` | Handles redirects manually, enforces a 5 MiB limit and standard ports, blocks HTTPS downgrades, and checks addresses for SSRF | Spring `RestClient`, JDK DNS/IP API, SLF4J |
| `UnsafeNewsUrlException` | Identifies blocked URLs as a distinct error category | Java exception |
| `HttpPublisherContentEnricher` | Fetches publisher HTML and extracts article/main/body text, language, and a same-host canonical URL | Jsoup, shared `HttpFetcher`, Spring component |
| `PublisherContentProperties` | Global and per-source switches | Spring Boot configuration properties |
| `PublisherContentConfiguration` | Enables property binding | Spring configuration |

### 4.9. Persistence adapters

| Class | Tables | Responsibility | Technologies |
|---|---|---|---|
| `JdbcNewsSourceRepository` | `news_sources` | Upserts a source while preserving its database switch | Spring JDBC `JdbcClient`, PostgreSQL `ON CONFLICT`, transactions |
| `JdbcIngestionRunStore` | `ingestion_runs`, `article_deliveries` | Starts runs, records completion or failure, and tracks failed deliveries by type | Spring JDBC, PostgreSQL, transactions |
| `JdbcIngestionCheckpointStore` | `ingestion_checkpoints` | Uses a SHA-256 query key and a monotonic upsert with `GREATEST` | Spring JDBC, PostgreSQL |
| `JdbcIngestionFailureStore` | `article_ingestion_failures` | Tracks retry counts and `RETRY/DEAD/RESOLVED` states under a row lock | Spring JDBC, PostgreSQL `FOR UPDATE`, SHA-256 |
| `JdbcArticleStore` | `articles`, deliveries, identities, payloads | Resolves identities, inserts or deduplicates articles, records provenance, and compresses raw payloads with GZIP | Spring JDBC, PostgreSQL `ON CONFLICT`, GZIP, transactions |
| `IngestionFailureProperties` / `IngestionFailureConfiguration` | — | Bind the maximum number of attempts | Spring Boot configuration properties |

The [initial ingestion migration](../src/main/resources/db/migration/V1__create_ingestion_schema.sql)
defines the tables, keys, and constraints. Later migrations update the schema.

### 4.10. Transactional outbox

| Class | Responsibility | Technologies |
|---|---|---|
| `JdbcTransactionalOutbox` | Implements `DomainEventPublisher`, serializes `NewsReceived`, and handles claims, acknowledgments, retries, and dead events | Spring JDBC, PostgreSQL JSONB, `FOR UPDATE SKIP LOCKED`, Jackson |
| `KafkaOutboxPublisher` | Scheduled polling, synchronous send with timeout, lease-aware state updates | Spring Kafka `KafkaTemplate`, Spring Scheduling, SLF4J/MDC |
| `ClaimedOutboxEvent` | Carries a claimed event and lease token | Java record |
| `OutboxProperties` | Topic, batch, lease, retry, attempts, timeout | Spring Boot configuration properties |
| `OutboxConfiguration` | Enables scheduling and property binding | Spring `@EnableScheduling` |

## 5. Main flows

### 5.1. A single ingestion run

```mermaid
sequenceDiagram
    autonumber
    participant Input as REST / cron
    participant Fetch as FetchNews
    participant Catalog as Source catalogs
    participant Run as Run/checkpoint/failure stores
    participant Provider as GNews / Google RSS
    participant Enrich as Publisher enricher
    participant Ingest as IngestArticle
    participant DB as JdbcArticleStore + PostgreSQL
    participant Outbox as JdbcTransactionalOutbox

    Input->>Fetch: execute(sourceCode, query)
    Fetch->>Catalog: requireAvailable + registerAndRequireEnabled
    Fetch->>Run: find checkpoint; start RUNNING
    Fetch->>Provider: fetch(window)
    Provider-->>Fetch: articles + failures + completedThrough
    Fetch->>Run: persist provider failures/retry state
    loop every fetched article
        Fetch->>Enrich: optional publisher HTML
        Enrich-->>Fetch: payload + final/canonical URL evidence
        Fetch->>Ingest: execute(...)
        Ingest->>DB: save article/delivery/identities/payload
        alt new article
            Ingest->>Outbox: publish NewsReceived in same transaction
        end
    end
    Fetch->>Run: complete run
    Fetch->>Run: advance checkpoint through completed or terminal work
    Fetch-->>Input: FetchNewsResult
```

### 5.2. Deduplication

Existing identities are checked in this order:

```text
VERIFIED_CANONICAL
  -> (source_id, provider_external_id)
  -> FINAL_URL
  -> PROVIDER_URL
```

Every matching identity must point to the same `article_id`. A mismatch raises
`ArticleIdentityConflictException`. For a new article, the strongest URL
determines the `article_key`. The resolver never automatically merges articles
based on `content_fingerprint`, so separate publications about the same event
remain distinct.

### 5.3. Outbox -> Kafka

```mermaid
stateDiagram-v2
    [*] --> PENDING
    PENDING --> IN_PROGRESS: claim + lease
    IN_PROGRESS --> PUBLISHED: Kafka ack + markPublished
    IN_PROGRESS --> PENDING: error, attempts remain
    IN_PROGRESS --> DEAD: max attempts
    IN_PROGRESS --> IN_PROGRESS: expired lease reclaimed
```

Delivery is at least once. Losing a database lease after a successful Kafka
send can cause a duplicate delivery. Downstream consumers must deduplicate
by `eventId`.

## 6. Database and Flyway

Six uncommitted incremental migrations were consolidated into a single baseline.

```text
src/main/resources/db/migration/V1__create_ingestion_schema.sql
```

The baseline creates ten tables for sources, runs, articles, deliveries,
checkpoints, failures, provider identities, URL identities, source payloads,
and the outbox.

Consolidation is safe before release. A local development database that
already lists the former `V1`–`V6` migrations in `flyway_schema_history` is
incompatible with this baseline and must be recreated. Keep the baseline
immutable after the public release.

## 7. Review findings and priorities

### P1 — required to complete ingestion

1. **Missing manual article API.** Only the provider ingestion route
   `/api/v1/ingestion/{sourceCode}` was available. The required
   `POST /api/v1/articles` endpoint was missing.
2. **Missing `articles_ingested_total` metric.** Actuator and Prometheus were
   configured, but ingestion had no dedicated counter.
3. **Google RSS can stall at the article limit.** If the candidate count
   exceeds `maxArticlesPerRun`, the run fails, the checkpoint stays unchanged,
   and the next window is at least as large. Process the oldest N candidates
   first and return a partial `completedThrough` boundary.
4. **Unsafe positional fallback in the decoder.** When Google omits request
   IDs, the decoder matches URLs by position even if rows are missing. Treat
   the entire fallback batch as failed when `decoded.size != pending.size`
   to prevent URLs from shifting to the wrong articles.
5. **Concurrent runs across processes.** `runningSourceCodes` protects only
   one JVM. A crash leaves stale `RUNNING` rows. Use a database lock, advisory
   lock, or partial unique index and define a recovery policy for startup.

### P2 — reliability and operations

6. **The Google decoder depends on a private API.** Track the proportion of
   `URL_RESOLUTION_FAILED` failures, add a circuit breaker or alert, and fail
   the run when failures become widespread.
7. **No throttling for Google parameter requests.** Up to N consecutive GETs
   followed by a batch POST can trigger HTTP 429 or a CAPTCHA. Introduce
   pacing or caching.
8. **`rpcContext` contains `US:en`.** The URL includes the locale, but the
   internal RPC context uses a fixed value. Pass the country and language
   dynamically and test the RU locale.
9. **The initial GNews window covers 12 hours with a 12-hour delay.**
   `FetchNews` starts at now-24h and the adapter caps the upper bound at
   now-12h. Confirm this behavior or calculate the lookback from `availableTo`.
10. **External strings can exceed VARCHAR limits.** `NewsArticle` accepts
    unrestricted `publisher` and `provider_external_id` values. The database
    limits these fields to 255 and 512 characters, respectively.
11. **No requeue operation or DLQ for `DEAD` outbox events.** The database
    records the state, but operators lack a way to resend an event or route
    it to a dedicated DLQ topic.
12. **Hidden checkpoint write failures.** The run is already marked complete
    when a failed write leaves the old cursor in place. Deduplication makes
    the retry idempotent, but operators need a metric or health signal to
    detect the failure.
13. **Incomplete protection against DNS rebinding.** After `InetAddress`
    checks the host, the transport performs its own DNS lookup.

### P3 — consistency and maintainability

14. The database constraint allows `SCHEDULED`, which the Java code never uses.
15. GNews timeouts are hard-coded and Google timeouts are configurable.
    Standardize the properties and HTTP factories.
16. Globally mapping `IllegalArgumentException` to HTTP 400 can misclassify
    internal errors. Prefer a dedicated request validation exception.

### Status as of 2026-11-09 (REL-17, REL-18)

| ID | Status |
|---|---|
| 1 | Fixed by adding `POST /api/v1/articles`. |
| 2 | Fixed by adding `articles.ingested`. |
| 3 | Fixed. Windows exceeding `maxArticlesPerRun` process the oldest articles first and return a partial `completedThrough` boundary. |
| 4 | Fixed. Without request IDs, positional matching requires equal row counts. A mismatch causes a retryable failure for the entire batch. |
| 5 | Fixed. V40 enforces one `RUNNING` row per source in the database. Stale runs are closed at application startup and when a run starts (`chainnews.ingestion.stale-run-timeout`, PT2H). |
| 6 | Partially fixed. Use `ingestion.fetch.failures{source,type}` to alert on the proportion of `type=URL_RESOLUTION_FAILED` failures. Widespread failures trigger a log warning, and the run continues. |
| 7 | Previously fixed with pacing and Retry-After support in `BatchExecuteGoogleNewsUrlResolver`. |
| 8 | Fixed. The RPC locale matches the requested edition (`COUNTRY:lang`). |
| 9 | Accepted. The initial GNews window is `[now-24h, now-12h]` (lookback minus `availability-delay`). |
| 10 | Fixed. `publisher` is truncated to 255 characters. Values exceeding 512 characters for `providerExternalId` or 16 for `language` are rejected as MAPPING_FAILED. |
| 11 | Fixed by adding requeue support for DEAD events. |
| 12 | Fixed by adding the `ingestion.checkpoint.save.failures{source}` metric. |
| 13 | Open. The second DNS lookup by the transport is an accepted MVP limitation. The HTTP client needs a pinned resolver. |
| 14–16 | Accepted as implemented. `SCHEDULED` is unused. GNews timeouts are fixed at 5 s / 20 s. Only the ingestion handler maps `IllegalArgumentException` to HTTP 400. |
| STG-04 | Accepted. Runs collect pages in memory up to the configured limits. Without RSS gap detection, outages longer than the feed history can result in missed articles. |

## 8. Changes since the previous review

- Added a transactional outbox and a Kafka publisher.
- Made creation of `news.received` atomic with storage of a new article.
- Moved `HttpFetcher` and the SSRF checks to the shared `adapter/http` package.
- Extracted publisher enrichment from the Google adapter for reuse by GNews.
- Replaced the `FETCH_FAILED` string with typed `NewsFetchFailureType` errors.
- Added persistent retry, dead, and resolved states.
- Updated URL normalization to strip `utm_*`, `gclid`, and `fbclid`.
- Added explicit provenance for final URLs and same-host `rel=canonical` URLs.
- Added provider identities and conflict detection.
- Enabled GZIP storage for original HTML and JSON payloads.
- Added counts and logs for RSS entries outside the requested window.
- Added the correlation ID, ingestion context, and outbox event ID to MDC.
- Documented the database schema separately and consolidated migrations into
  one baseline.
- Removed the obsolete `src/main/resources/schema.sql`. Flyway now owns
  the schema.
- Classified persistence failures. Identity and data conflicts are permanent.
  Temporary database outages trigger bounded retries. An unknown error ends
  the run without advancing the checkpoint.

## 9. Tests and verification

The forced `./gradlew test --rerun-tasks` run on 2026-10-10 passed.

- 67 tests covered `ingestion` directly.
- 6 tests covered the application and its architecture.
- All 73 unit, component, and architecture tests passed.

`StackCompatibilityIT` contains 14 Testcontainers scenarios covering PostgreSQL,
Kafka, Neo4j, Flyway, identities, payloads, checkpoints, failure state, and
the outbox. Testcontainers could not find an accessible Docker socket in the
review environment. The scenarios never reached their assertions, so integration
sign-off remained pending.

The highest-priority gaps in test coverage were as follows.

- Google decoder handling of a positional response with a missing row.
- Google RSS progress when the candidate count exceeds the limit.
- The RU/RU locale in Google's RPC context.
- Concurrent runs across instances and recovery of stale RUNNING rows.
- Outbox requeue, DLQ handling, and the Kafka consumer contract for duplicates.
- Extended persistence coverage of manual `POST /api/v1/articles` requests.
- Micrometer assertions for `articles_ingested_total`.
- The Day 2 load and backpressure scenario.

## 10. Related documents

- [`ingestion-news-sources-and-deduplication.md`](ingestion-news-sources-and-deduplication.md)
  covers incremental retrieval and startup.
- [`ingestion-google-news-guide.md`](ingestion-google-news-guide.md) covers GNews configuration.
- [Flyway migrations](../src/main/resources/db/migration/) define the schema
  and its evolution.
