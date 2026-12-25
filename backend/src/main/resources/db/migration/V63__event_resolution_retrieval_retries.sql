-- One retry row per mention whose unresolved retrieval failed before a snapshot existed.
-- A later attempt updates this row. It does not insert a second resolution decision.

CREATE TABLE event_resolution_retrieval_retries (
    mention_id UUID PRIMARY KEY,
    processing_version VARCHAR(150) NOT NULL,
    attempt_count INTEGER NOT NULL,
    max_attempts INTEGER NOT NULL,
    next_attempt_at TIMESTAMPTZ NOT NULL,
    last_reason VARCHAR(64) NOT NULL,
    status VARCHAR(16) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,

    CONSTRAINT event_resolution_retrieval_retries_mention_fk
        FOREIGN KEY (mention_id) REFERENCES event_mentions (id),
    CONSTRAINT event_resolution_retrieval_retries_attempt_positive
        CHECK (attempt_count > 0 AND max_attempts > 0),
    CONSTRAINT event_resolution_retrieval_retries_reason_not_blank
        CHECK (btrim(last_reason) <> ''),
    CONSTRAINT event_resolution_retrieval_retries_version_not_blank
        CHECK (btrim(processing_version) <> ''),
    CONSTRAINT event_resolution_retrieval_retries_status_check
        CHECK (status IN ('PENDING', 'EXHAUSTED', 'RESOLVED'))
);

CREATE INDEX event_resolution_retrieval_retries_due
    ON event_resolution_retrieval_retries (next_attempt_at)
    WHERE status = 'PENDING';
