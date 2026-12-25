CREATE TABLE graph_projection_inbox (
    message_id UUID PRIMARY KEY,
    aggregate_type VARCHAR(32) NOT NULL,
    aggregate_id UUID NOT NULL,
    aggregate_version BIGINT NOT NULL,
    fingerprint VARCHAR(64) NOT NULL,
    status VARCHAR(16) NOT NULL,
    outcome VARCHAR(32),
    attempt_count INTEGER NOT NULL DEFAULT 1,
    received_at TIMESTAMPTZ NOT NULL,
    completed_at TIMESTAMPTZ,
    last_error_code VARCHAR(100),
    CONSTRAINT graph_inbox_version_positive CHECK (aggregate_version > 0),
    CONSTRAINT graph_inbox_fingerprint_sha256 CHECK (fingerprint ~ '^[0-9a-f]{64}$'),
    CONSTRAINT graph_inbox_status_check CHECK (status IN ('RECEIVED', 'COMPLETED', 'RETRY', 'FAILED'))
);

CREATE TABLE graph_projection_aggregates (
    aggregate_type VARCHAR(32) NOT NULL,
    aggregate_id UUID NOT NULL,
    latest_version BIGINT NOT NULL,
    latest_fingerprint VARCHAR(64) NOT NULL,
    projection_status VARCHAR(32) NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (aggregate_type, aggregate_id),
    CONSTRAINT graph_aggregate_version_positive CHECK (latest_version > 0),
    CONSTRAINT graph_aggregate_fingerprint_sha256 CHECK (latest_fingerprint ~ '^[0-9a-f]{64}$')
);

CREATE TABLE graph_projection_failures (
    id BIGSERIAL PRIMARY KEY,
    message_id UUID NOT NULL REFERENCES graph_projection_inbox(message_id),
    error_code VARCHAR(100) NOT NULL,
    retryable BOOLEAN NOT NULL,
    failed_at TIMESTAMPTZ NOT NULL
);

CREATE TABLE graph_rebuild_runs (
    run_id UUID PRIMARY KEY,
    status VARCHAR(16) NOT NULL,
    event_count INTEGER NOT NULL DEFAULT 0,
    relation_count INTEGER NOT NULL DEFAULT 0,
    started_at TIMESTAMPTZ NOT NULL,
    finished_at TIMESTAMPTZ,
    error_code VARCHAR(100),
    CONSTRAINT graph_rebuild_status_check CHECK (status IN ('RUNNING', 'COMPLETED', 'FAILED'))
);

CREATE TABLE graph_projection_state (
    singleton BOOLEAN PRIMARY KEY DEFAULT TRUE CHECK (singleton),
    readiness VARCHAR(16) NOT NULL,
    last_success_at TIMESTAMPTZ,
    updated_at TIMESTAMPTZ NOT NULL,
    CONSTRAINT graph_readiness_check CHECK (readiness IN ('READY', 'REBUILDING', 'FAILED'))
);

INSERT INTO graph_projection_state(singleton, readiness, updated_at)
VALUES (TRUE, 'READY', CURRENT_TIMESTAMP);

CREATE INDEX graph_projection_inbox_status_idx ON graph_projection_inbox(status, received_at);
