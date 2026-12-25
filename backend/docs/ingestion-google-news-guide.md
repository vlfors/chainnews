# Google News and GNews ingestion guide

This guide explains how to configure, run, test, and troubleshoot the GNews API
adapter in ChainNews.

## What the module does

The adapter searches GNews by topic, language, and publisher country. It maps
the JSON response to the internal `NewsArticle` model and passes the articles to
the existing ingestion pipeline:

```text
GNews Search API
    -> GNewsApiAdapter
    -> optional publisher content enrichment
    -> NewsArticle
    -> FetchNews
    -> JdbcArticleStore
    -> PostgreSQL
```

The GNews adapter keeps the provider's JSON fragment and direct publisher URL.
By default, the shared publisher enricher also downloads the publisher page,
stores the compressed HTML, and replaces the normalized article content with
the extracted publisher text. Publisher fetching can be disabled globally or
per source; in that mode GNews `content` passes through unchanged.

## Prerequisites

- Java 25
- PostgreSQL 17, or the PostgreSQL service from `compose.yaml`
- A GNews account and API key from <https://gnews.io/>

The free GNews plan is suitable for development, but its `content` field is
truncated. A paid plan is required for full article content.

## Security

Never commit an API key to `application.yaml`, Git, test data, or documentation.
Provide it through an environment variable or a secret manager:

```bash
export CHAINNEWS_GNEWS_API_KEY="your-gnews-api-key"
```

The application sends the key in the `X-Api-Key` request header. It is not added
to the request URL. Revoke and replace a key if it is accidentally exposed.

## Configuration

The defaults are located in `src/main/resources/application.yaml`.

### Environment variables

| Variable | Default | Purpose |
|---|---:|---|
| `CHAINNEWS_INGESTION_FAILURE_MAX_ATTEMPTS` | `3` | Total attempts before a retryable per-article failure becomes `DEAD` and stops holding the checkpoint. |
| `CHAINNEWS_PUBLISHER_CONTENT_ENABLED` | `true` | Global switch for publisher-page fetching and HTML extraction. |
| `CHAINNEWS_GNEWS_PUBLISHER_CONTENT_ENABLED` | global value | Overrides publisher-page fetching for GNews. Set to `false` when the GNews plan already returns full content. |
| `CHAINNEWS_GOOGLE_NEWS_PUBLISHER_CONTENT_ENABLED` | global value | Overrides publisher-page fetching for Google News RSS. When disabled, the normalized content is only the RSS title. |
| `CHAINNEWS_GNEWS_API_KEY` | empty | GNews API key. Required when GNews is used. |
| `CHAINNEWS_GNEWS_AVAILABLE` | `false` | Makes the GNews adapter available in this deployment. Runtime activation is controlled by `news_sources.enabled`. |
| `CHAINNEWS_GNEWS_POLLING_ENABLED` | `false` | Registers the automatic GNews schedule. |
| `CHAINNEWS_GNEWS_MAX_ARTICLES` | `10` | Page size requested from GNews. |
| `CHAINNEWS_GNEWS_MAX_REQUESTS_PER_RUN` | `20` | Safety limit for API requests in one ingestion run. |
| `CHAINNEWS_GNEWS_REQUEST_INTERVAL` | `2s` | Conservative delay between requests for the free-plan one-request-per-second limit. |
| `CHAINNEWS_GNEWS_MAX_RETRIES` | `3` | Retry count for HTTP `429`, HTTP `5xx`, and transport failures. |
| `CHAINNEWS_GNEWS_AVAILABILITY_DELAY` | `12h` | Provider freshness lag subtracted from the ingestion upper bound. Use `0s` for a paid real-time plan. |
| `CHAINNEWS_GNEWS_QUERY` | `artificial intelligence` | Topic used by scheduled ingestion. |
| `CHAINNEWS_GNEWS_LANGUAGE` | `en` | Two-letter article language code. |
| `CHAINNEWS_GNEWS_COUNTRY` | `US` | Two-letter publisher country code. |
| `CHAINNEWS_GNEWS_CRON` | `0 0 3 * * *` | Spring cron expression, including seconds. |
| `CHAINNEWS_GNEWS_ZONE` | `Europe/Moscow` | Time zone used to evaluate the cron expression. |
| `CHAINNEWS_GOOGLE_NEWS_AVAILABLE` | `false` | Makes Google News RSS available in this deployment. Runtime activation is controlled by `news_sources.enabled`. |
| `CHAINNEWS_GOOGLE_NEWS_POLLING_ENABLED` | `false` | Enables or disables Google RSS polling. |
| `CHAINNEWS_GOOGLE_NEWS_CONNECT_TIMEOUT` | `5s` | Maximum connection-establishment time for RSS and publisher requests. |
| `CHAINNEWS_GOOGLE_NEWS_READ_TIMEOUT` | `20s` | Maximum blocking read time for RSS and publisher responses. |
| `CHAINNEWS_GOOGLE_NEWS_MAX_ARTICLES_PER_RUN` | `100` | Rejects an unexpectedly large RSS window before publisher downloads begin. |

`CHAINNEWS_GNEWS_MAX_ARTICLES` must be between 1 and 100 and must fit the
active GNews plan. The free plan currently allows up to 10 articles per request;
the Essential plan allows up to 25.

`CHAINNEWS_GNEWS_MAX_REQUESTS_PER_RUN` protects the daily quota when a query
returns many pages. When the limit is reached, the checkpoint advances only
through fully completed sub-windows; the remaining interval continues on the
next run.

Retries use exponential delays of 1, 2, and 4 seconds by default. Every retry
also consumes the per-run request budget. A paid plan can use a shorter request
interval, but it should remain within that plan's requests-per-second limit.

The default availability delay matches the free plan. It is part of checkpoint
correctness, not just a performance setting: advancing to the current time on a
delayed plan would skip articles that become visible 12 hours later. Set
`CHAINNEWS_GNEWS_AVAILABILITY_DELAY=0s` after switching to a real-time paid plan.

### Source activation modes

| Deployment `available` | DB `enabled` | Polling `enabled` | Result |
|---|---|---|---|
| `false` | any value | any value | Adapter is unavailable in this deployment. |
| `true` | `false` | any value | Runtime kill switch blocks manual and scheduled ingestion. |
| `true` | `true` | `false` | Manual ingestion is available; no automatic polling. |
| `true` | `true` | `true` | Manual and scheduled ingestion are available. |

On the first use, a missing `news_sources` row is created with `enabled=true`.
Later YAML changes never overwrite this database switch.

Configuration is read at startup. Restart the application after changing these
variables.

### Multiple scheduled topics

Every source schedule accepts an ordered `queries` list. For Google News RSS,
edit `application.yaml` (or provide equivalent external Spring configuration):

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

The scheduler processes the topics sequentially. One topic failure does not
stop the remaining topics. Checkpoints are independent per
`(source, query, language, country)`, while article deduplication is global. An
article already stored through an earlier topic is recorded as `DUPLICATE` and
is not inserted again. The application does not store article-to-topic
membership.

For a paid GNews plan that returns full content while Google RSS still needs
publisher extraction, use:

```bash
export CHAINNEWS_GNEWS_PUBLISHER_CONTENT_ENABLED=false
export CHAINNEWS_GOOGLE_NEWS_PUBLISHER_CONTENT_ENABLED=true
```

## Start the module locally

Run the commands from the `backend` directory.

### 1. Start PostgreSQL

```bash
docker compose up -d postgres
docker compose ps
```

Flyway applies the database migration when the Spring Boot application starts.

For a PostgreSQL instance outside Docker, configure:

```bash
export CHAINNEWS_POSTGRES_HOST=localhost
export CHAINNEWS_POSTGRES_PORT=5432
export CHAINNEWS_POSTGRES_DB=chainnews
export CHAINNEWS_POSTGRES_USER=chainnews
export CHAINNEWS_POSTGRES_PASSWORD=chainnews
```

### 2. Configure GNews

For manual GNews ingestion with automatic sources disabled:

```bash
export CHAINNEWS_GNEWS_API_KEY="your-gnews-api-key"
export CHAINNEWS_GNEWS_AVAILABLE=true
export CHAINNEWS_GNEWS_POLLING_ENABLED=false
export CHAINNEWS_GOOGLE_NEWS_AVAILABLE=false
export CHAINNEWS_GOOGLE_NEWS_POLLING_ENABLED=false
```

For automatic GNews ingestion:

```bash
export CHAINNEWS_GNEWS_API_KEY="your-gnews-api-key"
export CHAINNEWS_GNEWS_AVAILABLE=true
export CHAINNEWS_GNEWS_POLLING_ENABLED=true
export CHAINNEWS_GNEWS_QUERY="artificial intelligence"
export CHAINNEWS_GNEWS_LANGUAGE=en
export CHAINNEWS_GNEWS_COUNTRY=US
export CHAINNEWS_GNEWS_CRON="0 */30 * * * *"
export CHAINNEWS_GNEWS_ZONE=Europe/Moscow
```

The cron example runs every 30 minutes.

## Incremental retrieval algorithm

Each source, query, language, and country combination has its own persistent
checkpoint in `ingestion_checkpoints`.

1. On the first run, ChainNews requests the last 24 hours.
2. On later runs, `from` is the previous checkpoint minus 10 minutes. The
   overlap protects against delayed indexing and boundary timestamps.
3. `to` is fixed to the current UTC instant minus the configured provider
   availability delay (`12h` for free, normally `0s` for paid real-time).
4. The adapter requests all GNews pages for that interval. If GNews reports
   more than 1,000 results, the interval is split into smaller time windows.
5. Duplicate articles caused by the overlap or a split boundary are removed by
   GNews article ID in the adapter and by canonical URL in persistence.
6. The checkpoint advances only through a fully fetched interval. If one run's
   request budget is insufficient, the next run continues the catch-up from the
   last completed sub-window. A transient persistence failure holds progress
   only until its configured attempt limit; identity conflicts and invalid
   article data are terminal, while an unexpected runtime failure fails the run
   without advancing the checkpoint.

This makes frequent polling incremental: a 30-minute schedule normally
re-requests only the last 40 minutes, not the entire day. Deleting a checkpoint
causes the next run for that query to use the initial 24-hour lookback again.

### 3. Start the application

```bash
./gradlew bootRun
```

The default HTTP port is `8080`. Override it when necessary:

```bash
export CHAINNEWS_PORT=8081
./gradlew bootRun
```

### 4. Check application health

```bash
curl --fail http://localhost:8080/actuator/health
```

## Run ingestion manually

The manual HTTP route defaults to enabled with the `local` profile. In other
non-production environments, set `CHAINNEWS_INGESTION_MANUAL_HTTP_ENABLED=true`
before starting the application. The `prod` and `production` profiles disable
the route. Provider availability and polling have separate settings.

To search for English articles from US publishers, run the following command.

```bash
curl --fail-with-body -X POST --get \
  "http://localhost:8080/api/v1/ingestion/gnews" \
  --data-urlencode "query=artificial intelligence" \
  --data-urlencode "language=en" \
  --data-urlencode "country=US"
```

To search Russian-language articles for an English term, change the language
and country filters.

```bash
curl --fail-with-body -X POST --get \
  "http://localhost:8080/api/v1/ingestion/gnews" \
  --data-urlencode "query=artificial intelligence" \
  --data-urlencode "language=ru" \
  --data-urlencode "country=RU"
```

The response contains batch counters:

```json
{
  "discovered": 10,
  "stored": 8,
  "duplicates": 1,
  "failed": 1
}
```

`country` filters primarily by the publisher's country. It does not guarantee
that every returned article is about that country.

The query can contain exact phrases and GNews operators such as `AND`, `OR`, and
`NOT`. The adapter rejects queries longer than 200 characters.

## Verify stored data

When PostgreSQL is running through Docker Compose, inspect the registered
sources:

```bash
docker compose exec postgres \
  psql -U chainnews -d chainnews \
  -c "SELECT code, adapter_type, enabled FROM news_sources ORDER BY code;"
```

Inspect recent runs:

```bash
docker compose exec postgres \
  psql -U chainnews -d chainnews \
  -c "SELECT status, discovered_count, stored_count, duplicate_count, failed_count, started_at FROM ingestion_runs ORDER BY started_at DESC LIMIT 10;"
```

Inspect incremental checkpoints:

```bash
docker compose exec postgres \
  psql -U chainnews -d chainnews \
  -c "SELECT source_id, query, language, country, checkpoint_at FROM ingestion_checkpoints ORDER BY updated_at DESC;"
```

Inspect stored articles:

```bash
docker compose exec postgres \
  psql -U chainnews -d chainnews \
  -c "SELECT publisher, title, length(content) AS content_length, published_at FROM articles ORDER BY first_received_at DESC LIMIT 10;"
```

`articles` stores the normalized article. `article_deliveries` preserves the
GNews article ID, original URL, ingestion run, and delivery outcome.

## Field mapping

| GNews response | ChainNews field |
|---|---|
| `article.id` | `providerExternalId` |
| `article.url` | `originalUrl` and `canonicalUrl` |
| `article.title` | `title` |
| `article.content` | `content` before optional publisher enrichment |
| `article.publishedAt` | `publishedAt` |
| `article.lang` | `language` |
| `article.source.name` | `publisher` |

Malformed articles become individual `NewsFetchFailure` entries. They do not
discard other valid articles from the same GNews response.

## Enable both providers

Google News RSS and GNews can run at the same time:

```bash
export CHAINNEWS_GOOGLE_NEWS_AVAILABLE=true
export CHAINNEWS_GOOGLE_NEWS_POLLING_ENABLED=true
export CHAINNEWS_GNEWS_AVAILABLE=true
export CHAINNEWS_GNEWS_POLLING_ENABLED=true
```

Canonical URL deduplication prevents the same publisher article from being
inserted twice. Separate delivery records preserve the fact that it arrived
through more than one provider.

With publisher enrichment enabled, the identity policy prefers a verified
same-host canonical URL and also records the final redirect URL. With enrichment
disabled, GNews uses its stable article ID and provider URL. In that mode exact
cross-provider deduplication is only possible when both providers expose the
same normalized URL.

GNews does not currently provide server-side filtering by individual publisher.
Publisher allowlists or denylists would have to be applied inside ChainNews after
the API response, and filtered results would still consume the GNews quota.

## Tests

Run all tests:

```bash
./gradlew test
```

Force execution without cached test results:

```bash
./gradlew test --rerun-tasks
```

The tests cover time-window parameters, pagination, partial catch-up,
checkpoint overlap,
API-key header authentication, JSON mapping, per-article failures, missing
keys, quota errors, disabled sources, and Spring application context startup.

## Troubleshooting

### `GNews API key is not configured`

Set `CHAINNEWS_GNEWS_API_KEY` in the same shell that starts the application and
restart it.

### `News source is unavailable in this deployment: gnews`

Set `CHAINNEWS_GNEWS_AVAILABLE=true` and restart the application.

### `News source is disabled: gnews`

The runtime kill switch is off. Enable the existing source explicitly:

```sql
UPDATE news_sources
SET enabled = TRUE,
    updated_at = CURRENT_TIMESTAMP
WHERE code = 'gnews';
```

### `HTTP 403`

The daily quota may be exhausted, or the plan may not allow the requested
article count. Reduce `CHAINNEWS_GNEWS_MAX_ARTICLES`, check the GNews dashboard,
or wait for the quota reset.

### `HTTP 429`

The adapter automatically throttles and retries short bursts. If retries are
still exhausted, increase `CHAINNEWS_GNEWS_REQUEST_INTERVAL` or reduce the
number of concurrent application instances. The free plan permits one request
per second; paid plans permit more.

### Article content is short

The free plan truncates `content`. This is expected and is not caused by the
ChainNews adapter. Keep `CHAINNEWS_GNEWS_PUBLISHER_CONTENT_ENABLED=true` to
extract the publisher page, or use a paid GNews plan for full provider content.

### PostgreSQL connection failure

```bash
docker compose ps
docker compose logs postgres
```

Also verify the `CHAINNEWS_POSTGRES_*` variables.

### Scheduled ingestion does not run

Verify that GNews is available in the deployment, `news_sources.enabled` is true,
polling is enabled, the cron expression has six fields, and the configured time
zone is valid, and `polling.queries` contains at least one non-blank topic.
Scheduling is registered only at startup; the DB kill switch is checked on every
execution.

## Current limitations

- Articles fetched from multiple pages are accumulated before persistence.
  Therefore, an adapter failure discards the current run's fetched batch; the
  checkpoint remains unchanged and the interval is retried.
- Individual publishers cannot be selected through the GNews API.
- Full article content depends on the active subscription.
- Storage and redistribution of article text must comply with GNews terms and
  publisher copyright.

## References

- GNews documentation: <https://docs.gnews.io/>
- Search endpoint: <https://docs.gnews.io/endpoints/search-endpoint>
- Authentication: <https://docs.gnews.io/authentication>
- Error handling: <https://docs.gnews.io/error-handling>
- Pricing and plan limits: <https://gnews.io/pricing>
