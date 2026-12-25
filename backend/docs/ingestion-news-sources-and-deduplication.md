# Ingesting news from multiple sources and removing duplicates

## Delivered slice

The `ingestion` module has one use case and interchangeable provider adapters:

```text
manual REST call / configured schedule
        -> FetchNews
        -> NewsSourceRegistry
        -> GNewsApiAdapter | GoogleNewsRssAdapter
        -> optional shared publisher content enrichment
        -> JdbcArticleStore
        -> PostgreSQL
        -> transactional outbox
        -> Kafka news.received
```

`news_sources.adapter_type` selects the adapter implementation. The current
production-oriented provider is GNews; Google News RSS remains available as an
example adapter and uses Google URL resolution plus publisher-page extraction.

## Incremental GNews retrieval

For every `(source, query, language, country)` combination, `FetchNews` keeps a
checkpoint in `ingestion_checkpoints`.

- The first run requests a 24-hour lookback.
- Later runs start 10 minutes before the previous checkpoint to cover delayed
  indexing and boundary timestamps.
- GNews receives explicit `from`, `to`, `max`, and `page` parameters.
- The upper bound is shifted by the configured provider availability delay
  (`12h` for the free plan, `0s` for paid real-time access), preventing delayed
  articles from being skipped by the checkpoint.
- Large result sets are divided into smaller chronological time windows.
- The adapter throttles requests and retries HTTP `429`, HTTP `5xx`, and
  transport failures with exponential backoff.
- A per-run request budget protects the provider quota. If it is exhausted,
  the batch reports the last fully completed sub-window; the next run resumes
  catch-up from that checkpoint.
- Article persistence failures are classified before checkpoint advancement.
  Identity conflicts and invalid article data are terminal; transient database
  failures hold the checkpoint only until the configured attempt limit. An
  unexpected runtime failure fails the entire run and leaves the checkpoint
  unchanged. The overlap can redeliver articles, so database deduplication
  remains mandatory.

## Incremental Google News RSS retrieval

Google News RSS is unavailable by default. When explicitly made available, its default
cron runs every 15 minutes. One cron task processes the configured `queries`
sequentially in YAML order. A failure in one topic is recorded and does not
prevent later topics from running. Google RSS does not offer a reliable cursor
parameter, so ChainNews fetches each feed and applies its cursor locally before
expensive work:

1. `FetchNews` reads the checkpoint for the exact source, topic, language, and
   country.
2. The requested interval starts at the checkpoint minus a 10-minute overlap,
   or 24 hours ago on the first run.
3. The adapter parses each RSS `pubDate` and discards entries outside the
   interval before Google URL decoding or publisher-page download.
4. Accepted entries are resolved and downloaded; canonical URL deduplication
   protects against deliveries repeated by the overlap.
5. Failures are classified as permanent or retryable. Permanent failures do
   not hold the checkpoint. A retryable failure holds it at the article's
   publication timestamp only while its persisted attempt count is below the
   configured limit. The third failed attempt is `DEAD` by default, after which
   the checkpoint can advance.
6. A later successful delivery changes the tracked failure to `RESOLVED`.

Each topic has an independent checkpoint because the query is part of
`query_key`. Article identity remains global: if the same canonical article is
returned for two topics, the first delivery stores it and the later delivery is
classified as `DUPLICATE`. Topic membership is intentionally not persisted.

```yaml
chainnews:
  ingestion:
    sources:
      google-news:
        polling:
          queries:
            - artificial intelligence
            - bitcoin
            - cybersecurity
            - blockchain
```

Failure state is stored in `article_ingestion_failures` (Flyway baseline), keyed by
source and a SHA-256 hash of the provider location. HTTP `408`, `425`, `429`,
`5xx`, transport failures, and Google URL-resolution failures are retryable.
Malformed feed entries, unsafe URLs, invalid content, and publisher `4xx`
responses other than the explicitly retryable statuses are permanent.

Publisher responses are limited to 5 MiB. Connect/read timeouts and a maximum
number of articles per run are configurable. Publisher URLs and every redirect
target are rejected when they resolve to loopback, private, link-local,
multicast, or other special-use addresses.

Publisher-page fetching is enabled by default and can be disabled globally with
`CHAINNEWS_PUBLISHER_CONTENT_ENABLED=false`, or independently for GNews and
Google RSS with `CHAINNEWS_GNEWS_PUBLISHER_CONTENT_ENABLED` and
`CHAINNEWS_GOOGLE_NEWS_PUBLISHER_CONTENT_ENABLED`. A disabled source keeps the
content supplied by its adapter and does not store `PUBLISHER_HTML`.

The checkpoint row is identified by `(source_id, query_key)`, where:

```text
query_key = SHA-256(trim(topic) + NUL + lower(language) + NUL + upper(country))
```

The timestamp is deliberately not included in this hash. It is the mutable
`checkpoint_at` value of the same row; hashing it would create a new cursor
identity for every poll.

## Identity, provenance, and duplicates

Every fetched article carries URL evidence with explicit provenance:

- `VERIFIED_CANONICAL` — a same-host `<link rel="canonical">` read from the
  publisher page;
- `FINAL_URL` — the URL after a real publisher HTTP redirect chain;
- `PROVIDER_URL` — the best URL supplied or decoded by an adapter when no
  publisher request has established a final URL.

Existing identities are resolved in this order:

```text
VERIFIED_CANONICAL
    -> (source_id, provider_external_id)
    -> FINAL_URL
    -> PROVIDER_URL
```

The strongest available URL provides the deterministic `article_key` for a new
row. All observed URL aliases are registered in `article_url_identities`, while
provider identities are registered in `article_provider_identities`. If two
signals already point to different articles, ingestion raises an identity
conflict instead of silently merging them.

`articles` contains one normalized publication. `article_deliveries` contains
one record for every provider delivery, including provider article ID, original
URL, ingestion run, and duplicate outcome. The database uses
`INSERT ... ON CONFLICT (article_key) DO NOTHING`, so concurrent deliveries do
not create two `articles` rows while provenance remains available.

Different publisher URLs remain separate articles even when their text is
identical. Event extraction and event resolution decide later whether those
publications describe the same real-world event.

`content_fingerprint` is indexed for investigation and later similarity
analysis, but it is never an automatic duplicate key.

## Running GNews

Load the ignored local `.env`, start PostgreSQL, and run the application:

```bash
set -a
source .env
set +a
docker compose up -d postgres
./gradlew bootRun
```

Manual ingestion:

```bash
curl --fail-with-body -X POST --get \
  "http://localhost:8080/api/v1/ingestion/gnews" \
  --data-urlencode "query=artificial intelligence" \
  --data-urlencode "language=en" \
  --data-urlencode "country=US"
```

Automatic polling additionally requires:

```bash
export CHAINNEWS_GNEWS_AVAILABLE=true
export CHAINNEWS_GNEWS_POLLING_ENABLED=true
export CHAINNEWS_GNEWS_CRON="0 */30 * * * *"
```

`available` is deployment configuration. After the first registration,
`news_sources.enabled` is an independent runtime kill switch, while
`polling.enabled` controls only automatic scheduling.

See `ingestion-google-news-guide.md` for all configuration variables, plan limits,
database verification queries, and troubleshooting.

## Verification

```bash
./gradlew test
./gradlew integrationTest
```

Unit tests cover pagination, bounded time windows, request-budget catch-up,
checkpoint overlap, retries, mapping, and duplicate classification. Integration
tests exercise Flyway migrations and PostgreSQL constraints through
Testcontainers; they require an available Docker-compatible runtime.

## Deferred work

- cross-process scheduling lock and stale `RUNNING` recovery;
- streaming page-by-page persistence instead of accumulating the returned
  partial batch in memory;
- configurable RSS overlap and gap detection: Google RSS has no historical
  pagination, so a long outage or an item delayed beyond the overlap can exceed
  what the current feed can recover;
- event extraction and event-level resolution.
