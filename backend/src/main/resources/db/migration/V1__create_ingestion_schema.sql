-- Initial ingestion schema.
--
-- A source is an application connector such as google-news or gnews.
-- A publisher is the organization that published an article, such as Reuters.
-- Secrets remain outside PostgreSQL; deliveries and identity tables preserve
-- provider and URL provenance for deterministic deduplication and replay.

CREATE TABLE news_sources (
    id UUID PRIMARY KEY,
    code VARCHAR(100) NOT NULL,
    display_name VARCHAR(255) NOT NULL,
    adapter_type VARCHAR(100) NOT NULL,
    enabled BOOLEAN NOT NULL DEFAULT TRUE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,

    CONSTRAINT news_sources_code_key
        UNIQUE (code),
    CONSTRAINT news_sources_code_not_blank
        CHECK (btrim(code) <> ''),
    CONSTRAINT news_sources_display_name_not_blank
        CHECK (btrim(display_name) <> ''),
    CONSTRAINT news_sources_adapter_type_not_blank
        CHECK (btrim(adapter_type) <> '')
);

CREATE TABLE ingestion_runs (
    id UUID PRIMARY KEY,
    correlation_id UUID NOT NULL,
    source_id UUID NOT NULL,
    query TEXT,
    language VARCHAR(16),
    country VARCHAR(8),
    status VARCHAR(32) NOT NULL,
    discovered_count INTEGER NOT NULL DEFAULT 0,
    stored_count INTEGER NOT NULL DEFAULT 0,
    duplicate_count INTEGER NOT NULL DEFAULT 0,
    failed_count INTEGER NOT NULL DEFAULT 0,
    started_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    finished_at TIMESTAMPTZ,
    error_code VARCHAR(100),
    error_message TEXT,

    CONSTRAINT ingestion_runs_source_fk
        FOREIGN KEY (source_id)
        REFERENCES news_sources (id),
    CONSTRAINT ingestion_runs_status_check
        CHECK (status IN (
            'SCHEDULED',
            'RUNNING',
            'COMPLETED',
            'PARTIALLY_COMPLETED',
            'FAILED'
        )),
    CONSTRAINT ingestion_runs_counts_non_negative
        CHECK (
            discovered_count >= 0
            AND stored_count >= 0
            AND duplicate_count >= 0
            AND failed_count >= 0
        ),
    CONSTRAINT ingestion_runs_finished_at_check
        CHECK (
            (status IN ('SCHEDULED', 'RUNNING') AND finished_at IS NULL)
            OR
            (status IN ('COMPLETED', 'PARTIALLY_COMPLETED', 'FAILED')
                AND finished_at IS NOT NULL)
        )
);

CREATE TABLE articles (
    id UUID PRIMARY KEY,
    article_key VARCHAR(64) NOT NULL,
    publisher VARCHAR(255) NOT NULL,
    canonical_url TEXT NOT NULL,
    title TEXT NOT NULL,
    content TEXT NOT NULL,
    content_fingerprint VARCHAR(64) NOT NULL,
    language VARCHAR(16) NOT NULL,
    published_at TIMESTAMPTZ NOT NULL,
    first_received_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    processing_state VARCHAR(32) NOT NULL DEFAULT 'NEW',

    CONSTRAINT articles_article_key_key
        UNIQUE (article_key),
    CONSTRAINT articles_article_key_sha256_check
        CHECK (article_key ~ '^[0-9a-f]{64}$'),
    CONSTRAINT articles_content_fingerprint_sha256_check
        CHECK (content_fingerprint ~ '^[0-9a-f]{64}$'),
    CONSTRAINT articles_publisher_not_blank
        CHECK (btrim(publisher) <> ''),
    CONSTRAINT articles_canonical_url_not_blank
        CHECK (btrim(canonical_url) <> ''),
    CONSTRAINT articles_title_not_blank
        CHECK (btrim(title) <> ''),
    CONSTRAINT articles_content_not_blank
        CHECK (btrim(content) <> ''),
    CONSTRAINT articles_language_not_blank
        CHECK (btrim(language) <> ''),
    CONSTRAINT articles_processing_state_check
        CHECK (processing_state IN (
            'NEW',
            'PROCESSING',
            'COMPLETED',
            'FAILED',
            'RETRY'
        ))
);

CREATE TABLE article_deliveries (
    id UUID PRIMARY KEY,
    ingestion_run_id UUID NOT NULL,
    article_id UUID,
    provider_external_id VARCHAR(512),
    original_url TEXT NOT NULL,
    outcome VARCHAR(32) NOT NULL,
    received_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    error_code VARCHAR(100),
    error_message TEXT,

    CONSTRAINT article_deliveries_ingestion_run_fk
        FOREIGN KEY (ingestion_run_id)
        REFERENCES ingestion_runs (id),
    CONSTRAINT article_deliveries_article_fk
        FOREIGN KEY (article_id)
        REFERENCES articles (id),
    CONSTRAINT article_deliveries_original_url_not_blank
        CHECK (btrim(original_url) <> ''),
    CONSTRAINT article_deliveries_provider_external_id_not_blank
        CHECK (
            provider_external_id IS NULL
            OR btrim(provider_external_id) <> ''
        ),
    CONSTRAINT article_deliveries_outcome_check
        CHECK (outcome IN ('STORED', 'DUPLICATE', 'FAILED')),
    CONSTRAINT article_deliveries_result_check
        CHECK (
            (
                outcome IN ('STORED', 'DUPLICATE')
                AND article_id IS NOT NULL
                AND error_code IS NULL
            )
            OR
            (
                outcome = 'FAILED'
                AND article_id IS NULL
                AND error_code IS NOT NULL
            )
        )
);

CREATE TABLE ingestion_checkpoints (
    source_id UUID NOT NULL,
    query_key VARCHAR(64) NOT NULL,
    query TEXT NOT NULL,
    language VARCHAR(16) NOT NULL,
    country VARCHAR(8) NOT NULL,
    checkpoint_at TIMESTAMPTZ NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,

    CONSTRAINT ingestion_checkpoints_pk
        PRIMARY KEY (source_id, query_key),
    CONSTRAINT ingestion_checkpoints_source_fk
        FOREIGN KEY (source_id)
        REFERENCES news_sources (id),
    CONSTRAINT ingestion_checkpoints_query_key_sha256_check
        CHECK (query_key ~ '^[0-9a-f]{64}$'),
    CONSTRAINT ingestion_checkpoints_query_not_blank
        CHECK (btrim(query) <> ''),
    CONSTRAINT ingestion_checkpoints_language_not_blank
        CHECK (btrim(language) <> ''),
    CONSTRAINT ingestion_checkpoints_country_not_blank
        CHECK (btrim(country) <> '')
);

CREATE TABLE article_ingestion_failures (
    id UUID PRIMARY KEY,
    source_id UUID NOT NULL,
    failure_key VARCHAR(64) NOT NULL,
    location TEXT NOT NULL,
    published_at TIMESTAMPTZ,
    error_code VARCHAR(100) NOT NULL,
    retryable BOOLEAN NOT NULL,
    state VARCHAR(16) NOT NULL,
    attempt_count INTEGER NOT NULL DEFAULT 0,
    first_failed_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    last_failed_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    last_ingestion_run_id UUID,
    last_error TEXT NOT NULL,
    resolved_at TIMESTAMPTZ,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,

    CONSTRAINT article_ingestion_failures_source_fk
        FOREIGN KEY (source_id)
        REFERENCES news_sources (id),
    CONSTRAINT article_ingestion_failures_run_fk
        FOREIGN KEY (last_ingestion_run_id)
        REFERENCES ingestion_runs (id),
    CONSTRAINT article_ingestion_failures_source_key
        UNIQUE (source_id, failure_key),
    CONSTRAINT article_ingestion_failures_key_sha256_check
        CHECK (failure_key ~ '^[0-9a-f]{64}$'),
    CONSTRAINT article_ingestion_failures_location_not_blank
        CHECK (btrim(location) <> ''),
    CONSTRAINT article_ingestion_failures_error_code_not_blank
        CHECK (btrim(error_code) <> ''),
    CONSTRAINT article_ingestion_failures_state_check
        CHECK (state IN ('RETRY', 'DEAD', 'RESOLVED')),
    CONSTRAINT article_ingestion_failures_attempt_count_check
        CHECK (attempt_count >= 0),
    CONSTRAINT article_ingestion_failures_resolved_at_check
        CHECK (
            (state = 'RESOLVED' AND resolved_at IS NOT NULL)
            OR
            (state <> 'RESOLVED' AND resolved_at IS NULL)
        )
);

CREATE TABLE outbox_events (
    event_id UUID PRIMARY KEY,
    ingestion_run_id UUID NOT NULL,
    aggregate_type VARCHAR(100) NOT NULL,
    aggregate_id UUID NOT NULL,
    event_type VARCHAR(100) NOT NULL,
    topic VARCHAR(255) NOT NULL,
    partition_key VARCHAR(255) NOT NULL,
    correlation_id UUID NOT NULL,
    causation_id UUID,
    schema_version INTEGER NOT NULL,
    payload JSONB NOT NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'PENDING',
    attempt_count INTEGER NOT NULL DEFAULT 0,
    available_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    locked_until TIMESTAMPTZ,
    lock_token UUID,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    published_at TIMESTAMPTZ,
    last_error TEXT,

    CONSTRAINT outbox_events_ingestion_run_fk
        FOREIGN KEY (ingestion_run_id)
        REFERENCES ingestion_runs (id),
    CONSTRAINT outbox_events_article_fk
        FOREIGN KEY (aggregate_id)
        REFERENCES articles (id),
    CONSTRAINT outbox_events_article_event_key
        UNIQUE (aggregate_type, aggregate_id, event_type),
    CONSTRAINT outbox_events_aggregate_type_not_blank
        CHECK (btrim(aggregate_type) <> ''),
    CONSTRAINT outbox_events_event_type_not_blank
        CHECK (btrim(event_type) <> ''),
    CONSTRAINT outbox_events_topic_not_blank
        CHECK (btrim(topic) <> ''),
    CONSTRAINT outbox_events_partition_key_not_blank
        CHECK (btrim(partition_key) <> ''),
    CONSTRAINT outbox_events_schema_version_positive
        CHECK (schema_version > 0),
    CONSTRAINT outbox_events_attempt_count_non_negative
        CHECK (attempt_count >= 0),
    CONSTRAINT outbox_events_status_check
        CHECK (status IN ('PENDING', 'IN_PROGRESS', 'PUBLISHED', 'DEAD')),
    CONSTRAINT outbox_events_lock_check
        CHECK (
            (status = 'IN_PROGRESS'
                AND locked_until IS NOT NULL
                AND lock_token IS NOT NULL)
            OR
            (status <> 'IN_PROGRESS'
                AND locked_until IS NULL
                AND lock_token IS NULL)
        ),
    CONSTRAINT outbox_events_published_at_check
        CHECK (
            (status = 'PUBLISHED' AND published_at IS NOT NULL)
            OR
            (status <> 'PUBLISHED' AND published_at IS NULL)
        )
);

CREATE TABLE article_provider_identities (
    source_id UUID NOT NULL,
    provider_external_id VARCHAR(512) NOT NULL,
    article_id UUID NOT NULL,
    first_seen_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,

    CONSTRAINT article_provider_identities_pk
        PRIMARY KEY (source_id, provider_external_id),
    CONSTRAINT article_provider_identities_source_fk
        FOREIGN KEY (source_id)
        REFERENCES news_sources (id),
    CONSTRAINT article_provider_identities_article_fk
        FOREIGN KEY (article_id)
        REFERENCES articles (id),
    CONSTRAINT article_provider_identities_external_id_not_blank
        CHECK (btrim(provider_external_id) <> '')
);

CREATE TABLE article_url_identities (
    normalized_url_hash VARCHAR(64) PRIMARY KEY,
    normalized_url TEXT NOT NULL,
    article_id UUID NOT NULL,
    identity_kind VARCHAR(32) NOT NULL,
    first_seen_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,

    CONSTRAINT article_url_identities_article_fk
        FOREIGN KEY (article_id)
        REFERENCES articles (id),
    CONSTRAINT article_url_identities_hash_sha256_check
        CHECK (normalized_url_hash ~ '^[0-9a-f]{64}$'),
    CONSTRAINT article_url_identities_url_not_blank
        CHECK (btrim(normalized_url) <> ''),
    CONSTRAINT article_url_identities_kind_check
        CHECK (identity_kind IN (
            'VERIFIED_CANONICAL',
            'FINAL_URL',
            'PROVIDER_URL'
        ))
);

CREATE TABLE article_source_payloads (
    id UUID PRIMARY KEY,
    article_delivery_id UUID NOT NULL,
    payload_kind VARCHAR(50) NOT NULL,
    original_url TEXT NOT NULL,
    final_url TEXT NOT NULL,
    media_type VARCHAR(255) NOT NULL,
    compression VARCHAR(20) NOT NULL,
    payload BYTEA NOT NULL,
    uncompressed_size INTEGER NOT NULL,
    payload_fingerprint VARCHAR(64) NOT NULL,
    fetched_at TIMESTAMPTZ NOT NULL,
    stored_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,

    CONSTRAINT article_source_payloads_delivery_fk
        FOREIGN KEY (article_delivery_id)
        REFERENCES article_deliveries (id),
    CONSTRAINT article_source_payloads_delivery_kind_key
        UNIQUE (article_delivery_id, payload_kind),
    CONSTRAINT article_source_payloads_kind_check
        CHECK (payload_kind IN ('PUBLISHER_HTML', 'GNEWS_ARTICLE_JSON')),
    CONSTRAINT article_source_payloads_original_url_not_blank
        CHECK (btrim(original_url) <> ''),
    CONSTRAINT article_source_payloads_final_url_not_blank
        CHECK (btrim(final_url) <> ''),
    CONSTRAINT article_source_payloads_media_type_not_blank
        CHECK (btrim(media_type) <> ''),
    CONSTRAINT article_source_payloads_compression_check
        CHECK (compression IN ('GZIP')),
    CONSTRAINT article_source_payloads_payload_not_empty
        CHECK (octet_length(payload) > 0),
    CONSTRAINT article_source_payloads_size_positive
        CHECK (uncompressed_size > 0),
    CONSTRAINT article_source_payloads_fingerprint_sha256_check
        CHECK (payload_fingerprint ~ '^[0-9a-f]{64}$')
);

CREATE INDEX news_sources_enabled_adapter_type_idx
    ON news_sources (adapter_type)
    WHERE enabled = TRUE;

CREATE INDEX ingestion_runs_source_started_at_idx
    ON ingestion_runs (source_id, started_at DESC);

CREATE INDEX ingestion_runs_status_started_at_idx
    ON ingestion_runs (status, started_at);

CREATE INDEX ingestion_runs_correlation_id_idx
    ON ingestion_runs (correlation_id);

CREATE INDEX articles_published_at_idx
    ON articles (published_at DESC);

CREATE INDEX articles_publisher_published_at_idx
    ON articles (publisher, published_at DESC);

CREATE INDEX articles_content_fingerprint_idx
    ON articles (content_fingerprint);

CREATE INDEX articles_pending_processing_idx
    ON articles (processing_state, first_received_at)
    WHERE processing_state IN ('NEW', 'RETRY');

CREATE INDEX article_deliveries_run_idx
    ON article_deliveries (ingestion_run_id);

CREATE INDEX article_deliveries_article_received_at_idx
    ON article_deliveries (article_id, received_at DESC)
    WHERE article_id IS NOT NULL;

CREATE INDEX article_deliveries_provider_external_id_idx
    ON article_deliveries (provider_external_id)
    WHERE provider_external_id IS NOT NULL;

CREATE INDEX ingestion_checkpoints_updated_at_idx
    ON ingestion_checkpoints (updated_at);

CREATE INDEX article_ingestion_failures_retry_idx
    ON article_ingestion_failures (last_failed_at)
    WHERE state = 'RETRY';

CREATE INDEX article_ingestion_failures_source_state_idx
    ON article_ingestion_failures (source_id, state);

CREATE INDEX outbox_events_pending_idx
    ON outbox_events (available_at, created_at)
    WHERE status = 'PENDING';

CREATE INDEX outbox_events_expired_lock_idx
    ON outbox_events (locked_until)
    WHERE status = 'IN_PROGRESS';

CREATE INDEX outbox_events_correlation_id_idx
    ON outbox_events (correlation_id);

CREATE INDEX article_provider_identities_article_idx
    ON article_provider_identities (article_id);

CREATE INDEX article_url_identities_article_idx
    ON article_url_identities (article_id);

CREATE INDEX article_source_payloads_delivery_idx
    ON article_source_payloads (article_delivery_id);

CREATE INDEX article_source_payloads_fingerprint_idx
    ON article_source_payloads (payload_fingerprint);
