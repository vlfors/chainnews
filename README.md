# ChainNews

ChainNews collects news articles, identifies the events they describe, and
evaluates evidence for causal links between events. Use the HTTP API to find
an event and explore the published chains it belongs to.

The backend is a modular monolith built with **Java 25**, **Spring Boot 4**,
and **Spring Modulith**. The [backend directory](backend/) contains the source
code, Gradle Wrapper, and application configuration.

## Quick start without model calls

You need JDK 25, Docker with Compose, Bash, OpenSSL, and curl.
The [development Compose configuration](backend/compose.yaml) publishes
ports `5432`, `9092`, `7474`, and `7687` on the host. Run it on a trusted
network. The application also needs port `8080`.

Start at the repository root in a clean shell with no active Spring profiles
or ChainNews environment variables. This setup works without a `.env` file.

```bash
cd backend
docker compose up -d --wait
CHAINNEWS_QUERY_ENABLED=true \
CHAINNEWS_QUERY_CURSOR_SECRET="$(openssl rand -hex 32)" \
./gradlew bootRun --args='--server.address=127.0.0.1'
```

Compose starts PostgreSQL, Kafka, and Neo4j. Flyway applies database migrations
when the application starts. The command enables the read API and generates a
temporary secret for pagination cursors. Each restart with a new secret
invalidates old cursors, so start again from the first page.

In a second terminal, check readiness and request both catalogs.

```bash
curl -fsS http://127.0.0.1:8080/actuator/health/readiness
curl -fsS 'http://127.0.0.1:8080/api/v1/events?limit=5'
curl -fsS 'http://127.0.0.1:8080/api/v1/chains?limit=5'
```

All three requests should return HTTP 200. The readiness response should show
`"status": "UP"`. On a fresh database, both catalogs return `"items": []`.

To make existing data visible, set `CHAINNEWS_QUERY_PUBLIC_SOURCES` to a
comma-separated list of approved sources. An empty list keeps both catalogs
empty even when the database contains events.

To stop the application, press `Ctrl+C` in the first terminal. Run
`docker compose stop` from `backend/` to stop the services and preserve their data.

## Read API

All four endpoints support `GET` and `HEAD`. Event and chain IDs are UUIDs.

| Path | Result |
| --- | --- |
| `/api/v1/events?q=bitcoin&limit=20` | Events matching the search term. Omit `q` to browse the catalog. |
| `/api/v1/events/{eventId}/chains` | Published chains that include the event. |
| `/api/v1/chains` | The catalog of published chains. |
| `/api/v1/chains/{chainId}` | The ordered steps of a single chain. |

The [OpenAPI specification](backend/docs/query-openapi.yaml) describes request
parameters, pagination, responses, and errors. The `Admin` section covers
internal operations for development and testing.

## How ChainNews processes articles

1. `ingestion` receives articles and filters out duplicates. `events` extracts
   event mentions and matches them to canonical events.
2. `candidates` proposes event pairs for analysis. `causality` evaluates the
   direction of each proposed link, the evidence, and alternative explanations.
3. `validation` records decisions and tracks changes to relationships. `graph`
   updates the Neo4j projection. `query` serves data that passes publication checks.

When model review is enabled, Luna makes the initial assessment. Terra reviews
cases that need further analysis. Sol resolves material disagreements.

PostgreSQL is the source of truth. The Neo4j projection can be rebuilt from
PostgreSQL. Modules exchange events through a transactional outbox and Kafka.
See [architecture and module boundaries](backend/docs/architecture-modular-monolith.md)
for details.

## Configuration

The quick start leaves automatic news collection and event extraction disabled.
To connect news sources, follow the [ingestion guide](backend/docs/ingestion-google-news-guide.md).
See [backend/.env.example](backend/.env.example) for available settings.
Set only the environment variables you need and keep credentials out of Git.

- The `local` profile uses Ollama and enables event extraction by default.
  With extraction enabled, readiness requires both
  `CHAINNEWS_EVENT_EMBEDDING_ENABLED=true` and `CHAINNEWS_EVENT_RESOLUTION_MESSAGING_ENABLED=true`.
  To run without a model, set `CHAINNEWS_EVENT_EXTRACTION_ENABLED=false`.
- The `openrouter` profile connects to external models. Use it separately from
  `local`. Configure [spending limits and cost tracking](backend/docs/models-run-budget-contract.md)
  before starting a paid run.
- The `prod` and `production` profiles block internal HTTP routes. Run
  `./start-preprod.sh --help` from `backend/` for deployment options.
  The [preproduction launcher](backend/start-preprod.sh) supports HTTPS
  through [Caddy](backend/Caddyfile).

## Build and test

Run these commands from `backend/`. The integration tests require Docker.

```bash
./gradlew bootJar
./gradlew test
./gradlew integrationTest --tests '*.ProductionHttpSecurityIT'
./gradlew integrationTest --tests '*.CausalBenchmarkImplicitScriptedIT'
```

Gradle writes the executable JAR to `build/libs/` and HTML test reports to
`build/reports/tests/`. The first integration test checks HTTP route isolation.
The second runs the [v6 benchmark](backend/src/integrationTest/resources/benchmark-set-v6.json)
with scripted model responses. Both tests run without paid API calls.

## Documentation

- [Backend documentation](backend/docs/)
- [News sources and deduplication](backend/docs/ingestion-news-sources-and-deduplication.md)
- [Event extraction responsibilities](backend/docs/events-extraction-boundary.md)
- [Event ontology](backend/docs/events-ontology-v2.md)
- [Reliable event delivery](backend/docs/events-reliable-delivery-contract.md)
