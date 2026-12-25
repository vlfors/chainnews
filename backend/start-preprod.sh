#!/usr/bin/env bash
set +x
set -euo pipefail

usage() {
    cat <<'USAGE'
Usage:
  start-preprod.sh [--https api.example.org] --jar /path/to/chainnews-boot.jar
  start-preprod.sh [--https api.example.org] --image registry/chainnews:tag
  start-preprod.sh [--https api.example.org] --check
  start-preprod.sh --status | --stop

--jar builds a Java 25 runtime image from a prepared Gradle bootJar.
--image uses a published runtime image containing curl for the readiness check.
State is stored in named Docker volumes in project chainnews-preprod.
The API binds to 127.0.0.1:8080 by default. Use an SSH tunnel for remote access.
--https publishes the four read routes through Caddy on 443 with redirects on 80.
Set up DNS first. Repeat --https with the same domain on each public deployment.
Configuration lives in .env.preprod next to the script unless
CHAINNEWS_PREPROD_ENV_FILE is set. Edit it to change the port or provider flags.
--check validates an existing environment without starting containers.
USAGE
}

fail() {
    printf '%s\n' "$*" >&2
    exit 1
}

export CHAINNEWS_PREPROD_DOMAIN=
if [[ ${1:-} == --https ]]; then
    domain=${2:-}
    [[ ${#domain} -le 253 && $domain =~ ^([a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?\.)+[a-z]{2,63}$ ]] \
        || fail 'Expected a DNS hostname without a scheme, port or path after --https.'
    CHAINNEWS_PREPROD_DOMAIN=$domain
    shift 2
fi
action=${1:---help}
case "$action" in
    --help|-h) usage; exit ;;
    --jar|--image)
        [[ $# == 2 && -n $2 && $2 != -* ]] || fail "Expected a value for $action."
        ;;
    --status|--stop|--check)
        [[ $# == 1 ]] || fail "Unexpected arguments for $action."
        ;;
    *) usage >&2; exit 1 ;;
esac
if [[ $action == --jar ]]; then
    [[ -f $2 && -s $2 ]] || fail 'Provide a nonempty Gradle bootJar file.'
fi

base_dir=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)
if [[ -n $CHAINNEWS_PREPROD_DOMAIN ]]; then
    [[ -f $base_dir/Caddyfile ]] || fail 'Place Caddyfile next to the preprod script.'
fi
project=chainnews-preprod
engine=(env -u DOCKER_HOST -u DOCKER_CONTEXT docker --host unix:///var/run/docker.sock)
export CHAINNEWS_PREPROD_ENV_FILE
CHAINNEWS_PREPROD_ENV_FILE=$(realpath -m -- "${CHAINNEWS_PREPROD_ENV_FILE:-$base_dir/.env.preprod}")
[[ ${CHAINNEWS_PREPROD_ENV_FILE##*/} != .env ]] || fail 'Use a separate .env.preprod file.'
export CHAINNEWS_PREPROD_IMAGE=chainnews-preprod:local
if [[ $action == --image ]]; then
    CHAINNEWS_PREPROD_IMAGE=$2
fi
"${engine[@]}" compose version >/dev/null

scratch=
trap 'if [[ -n $scratch ]]; then rm -rf -- "$scratch"; fi' EXIT

random_hex() {
    od -An -v -N32 -tx1 /dev/urandom | tr -d ' \n'
}

if [[ ! -e $CHAINNEWS_PREPROD_ENV_FILE ]]; then
    [[ $action == --jar || $action == --image ]] || fail 'The preprod environment file does not exist.'
    volumes=$("${engine[@]}" volume ls --quiet --filter "label=com.docker.compose.project=$project")
    [[ -z $volumes ]] || fail 'Restore the preprod environment file that belongs to the existing volumes.'
    scratch=$(mktemp -d -- "$(dirname -- "$CHAINNEWS_PREPROD_ENV_FILE")/.chainnews-preprod.XXXXXXXX")
    (
        umask 077
        cat >"$scratch/env" <<ENV
CHAINNEWS_PREPROD_POSTGRES_PASSWORD=$(random_hex)
CHAINNEWS_PREPROD_NEO4J_PASSWORD=$(random_hex)
CHAINNEWS_PREPROD_CURSOR_SECRET=$(random_hex)
CHAINNEWS_PREPROD_HTTP_PORT=8080

CHAINNEWS_QUERY_ENABLED=true
CHAINNEWS_QUERY_PUBLIC_SOURCES=

# Leave sources and provider calls off unless deliberately enabling a capped run.
# Set CHAINNEWS_PREPROD_EXTRA_PROFILES=,openrouter to add the OpenRouter profile,
# then configure provider credentials, embeddings and a run budget here
# using .env.example as the reference.
CHAINNEWS_PREPROD_EXTRA_PROFILES=
CHAINNEWS_GOOGLE_NEWS_AVAILABLE=false
CHAINNEWS_GOOGLE_NEWS_POLLING_ENABLED=false
CHAINNEWS_GOOGLE_NEWS_MAX_ARTICLES_PER_RUN=15
CHAINNEWS_GNEWS_AVAILABLE=false
CHAINNEWS_GNEWS_POLLING_ENABLED=false
CHAINNEWS_EVENT_EXTRACTION_ENABLED=false
CHAINNEWS_EVENT_EMBEDDING_ENABLED=false
CHAINNEWS_CAUSALITY_ENABLED=false
CHAINNEWS_PAID_BUDGET_ENABLED=false
CHAINNEWS_PAID_BUDGET_MAX_CONCURRENCY=1
ENV
    )
    ln -- "$scratch/env" "$CHAINNEWS_PREPROD_ENV_FILE"
    rm -rf -- "$scratch"
    scratch=
    printf 'Created %s\n' "$CHAINNEWS_PREPROD_ENV_FILE"
fi

compose_definition() {
    cat <<'COMPOSE'
x-service: &service
  restart: unless-stopped
  logging:
    driver: local
    options:
      max-size: "10m"
      max-file: "3"

services:
  postgres:
    <<: *service
    image: postgres:18-alpine
    mem_limit: 1750m
    environment:
      POSTGRES_DB: chainnews
      POSTGRES_USER: chainnews
      POSTGRES_PASSWORD: ${CHAINNEWS_PREPROD_POSTGRES_PASSWORD:?set the preprod PostgreSQL password}
    command: ["postgres", "-c", "shared_buffers=384MB", "-c", "max_connections=40"]
    volumes:
      - postgres-data:/var/lib/postgresql
    healthcheck:
      test: ["CMD", "pg_isready", "-h", "127.0.0.1", "-U", "chainnews", "-d", "chainnews"]
      interval: 5s
      timeout: 3s
      retries: 20

  kafka:
    <<: *service
    image: apache/kafka:4.1.0
    mem_limit: 1750m
    environment:
      CLUSTER_ID: MkU3OEVBNTcwNTJENDM2Qk
      KAFKA_NODE_ID: "1"
      KAFKA_PROCESS_ROLES: broker,controller
      KAFKA_LISTENERS: PLAINTEXT://0.0.0.0:19092,CONTROLLER://0.0.0.0:9093
      KAFKA_ADVERTISED_LISTENERS: PLAINTEXT://kafka:19092
      KAFKA_INTER_BROKER_LISTENER_NAME: PLAINTEXT
      KAFKA_CONTROLLER_LISTENER_NAMES: CONTROLLER
      KAFKA_LISTENER_SECURITY_PROTOCOL_MAP: CONTROLLER:PLAINTEXT,PLAINTEXT:PLAINTEXT
      KAFKA_CONTROLLER_QUORUM_VOTERS: 1@localhost:9093
      KAFKA_OFFSETS_TOPIC_REPLICATION_FACTOR: "1"
      KAFKA_TRANSACTION_STATE_LOG_REPLICATION_FACTOR: "1"
      KAFKA_TRANSACTION_STATE_LOG_MIN_ISR: "1"
      KAFKA_GROUP_INITIAL_REBALANCE_DELAY_MS: "0"
      KAFKA_HEAP_OPTS: -Xms512m -Xmx768m
      KAFKA_LOG_DIRS: /var/lib/kafka/data
      KAFKA_LOG_RETENTION_HOURS: "72"
      KAFKA_LOG_RETENTION_BYTES: "268435456"
      KAFKA_LOG_SEGMENT_BYTES: "67108864"
    volumes:
      - kafka-data:/var/lib/kafka/data
    healthcheck:
      test: ["CMD-SHELL", "KAFKA_HEAP_OPTS='-Xms64m -Xmx128m' /opt/kafka/bin/kafka-topics.sh --bootstrap-server localhost:19092 --list >/dev/null"]
      interval: 15s
      timeout: 10s
      retries: 12
      start_period: 20s

  neo4j:
    <<: *service
    image: neo4j:2026.07.1-community
    mem_limit: 2750m
    environment:
      NEO4J_AUTH: neo4j/${CHAINNEWS_PREPROD_NEO4J_PASSWORD:?set the preprod Neo4j password}
      NEO4J_server_memory_heap_initial__size: 1G
      NEO4J_server_memory_heap_max__size: 1G
      NEO4J_server_memory_pagecache_size: 768M
    volumes:
      - neo4j-data:/data
    healthcheck:
      test: ["CMD-SHELL", 'NEO4J_PASSWORD="$${NEO4J_AUTH#*/}" cypher-shell -u neo4j "RETURN 1" >/dev/null']
      interval: 15s
      timeout: 10s
      retries: 12
      start_period: 25s

  app:
    <<: *service
    image: ${CHAINNEWS_PREPROD_IMAGE:?set by start-preprod.sh}
    mem_limit: 2250m
    env_file: ${CHAINNEWS_PREPROD_ENV_FILE:?set by start-preprod.sh}
    environment:
      SPRING_PROFILES_ACTIVE: prod${CHAINNEWS_PREPROD_EXTRA_PROFILES:-}
      CHAINNEWS_PORT: "8080"
      CHAINNEWS_POSTGRES_HOST: postgres
      CHAINNEWS_POSTGRES_PORT: "5432"
      CHAINNEWS_POSTGRES_DB: chainnews
      CHAINNEWS_POSTGRES_USER: chainnews
      CHAINNEWS_POSTGRES_PASSWORD: ${CHAINNEWS_PREPROD_POSTGRES_PASSWORD:?set the preprod PostgreSQL password}
      CHAINNEWS_KAFKA_BOOTSTRAP_SERVERS: kafka:19092
      CHAINNEWS_NEO4J_URI: bolt://neo4j:7687
      CHAINNEWS_NEO4J_USER: neo4j
      CHAINNEWS_NEO4J_PASSWORD: ${CHAINNEWS_PREPROD_NEO4J_PASSWORD:?set the preprod Neo4j password}
      CHAINNEWS_QUERY_CURSOR_SECRET: ${CHAINNEWS_PREPROD_CURSOR_SECRET:?set the preprod cursor secret}
      MANAGEMENT_SERVER_PORT: "8081"
      MANAGEMENT_SERVER_ADDRESS: 127.0.0.1
      JAVA_TOOL_OPTIONS: -Xms256m -Xmx1g
COMPOSE
    if [[ -n $CHAINNEWS_PREPROD_DOMAIN ]]; then
        cat <<'COMPOSE'
      CHAINNEWS_FORWARD_HEADERS_STRATEGY: NATIVE
      CHAINNEWS_TRUSTED_PROXIES: 172.30.253.2/32
    networks: [default, ingress]
COMPOSE
    else
        cat <<'COMPOSE'
      CHAINNEWS_FORWARD_HEADERS_STRATEGY: NONE
    ports:
      - "127.0.0.1:${CHAINNEWS_PREPROD_HTTP_PORT:-8080}:8080"
COMPOSE
    fi
    cat <<'COMPOSE'
    depends_on:
      postgres: {condition: service_healthy}
      kafka: {condition: service_healthy}
      neo4j: {condition: service_healthy}
    healthcheck:
      test: ["CMD", "curl", "-fsS", "http://127.0.0.1:8081/actuator/health/readiness"]
      interval: 10s
      timeout: 5s
      retries: 12
      start_period: 45s

COMPOSE
    if [[ -n $CHAINNEWS_PREPROD_DOMAIN || $action == --stop || $action == --status ]]; then
        cat <<'COMPOSE'
  caddy:
    <<: *service
    image: caddy:2.11.9-alpine
    environment:
      CHAINNEWS_PREPROD_DOMAIN: ${CHAINNEWS_PREPROD_DOMAIN}
    depends_on:
      app: {condition: service_healthy}
    networks:
      ingress:
        ipv4_address: 172.30.253.2
    ports:
      - "80:80"
      - "443:443"
    volumes:
      - type: bind
        source: ./Caddyfile
        target: /etc/caddy/Caddyfile
        read_only: true
        bind: {create_host_path: false}
      - caddy-data:/data
      - caddy-config:/config

networks:
  ingress:
    ipam:
      config:
        - subnet: 172.30.253.0/29
COMPOSE
    fi
    cat <<'COMPOSE'
volumes:
  postgres-data:
  kafka-data:
  neo4j-data:
  caddy-data:
  caddy-config:
COMPOSE
}

compose() {
    compose_definition | "${engine[@]}" compose --project-name "$project" --project-directory "$base_dir" \
        --env-file "$CHAINNEWS_PREPROD_ENV_FILE" -f - "$@"
}

compose config --quiet
case "$action" in
    --check) printf 'Compose configuration is valid.\n'; exit ;;
    --status) compose ps; exit ;;
    --stop) compose stop; exit ;;
esac

if [[ -z $CHAINNEWS_PREPROD_DOMAIN ]]; then
    public_proxy=$("${engine[@]}" ps -q --filter "label=com.docker.compose.project=$project" \
        --filter "label=com.docker.compose.service=caddy")
    [[ -z $public_proxy ]] || fail 'Caddy is running. Repeat --https DOMAIN or run --stop before switching to private mode.'
fi
case "$action" in
    --image) "${engine[@]}" image pull "$CHAINNEWS_PREPROD_IMAGE" ;;
    --jar)
        scratch=$(mktemp -d)
        cp -- "$2" "$scratch/app.jar"
        "${engine[@]}" build -t "$CHAINNEWS_PREPROD_IMAGE" -f - "$scratch" <<'DOCKERFILE'
FROM eclipse-temurin:25-jre-noble
RUN apt-get update && apt-get install -y --no-install-recommends curl \
    && rm -rf /var/lib/apt/lists/*
WORKDIR /app
COPY --chown=10001:10001 app.jar app.jar
USER 10001:10001
ENTRYPOINT ["java", "-jar", "app.jar"]
DOCKERFILE
        ;;
esac

compose up -d --no-build --pull missing --wait --wait-timeout 300
if [[ -n $CHAINNEWS_PREPROD_DOMAIN ]]; then
    printf 'Check DNS, certificate issuance and the public API at https://%s/api/v1/events\n' "$CHAINNEWS_PREPROD_DOMAIN"
else
    printf 'ChainNews API is available on http://%s/api/v1/events\n' "$(compose port app 8080)"
fi
