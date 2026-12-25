-- A lease claim is queue scheduling, not a paid provider attempt.
ALTER TABLE causal_model_review_work
    ADD COLUMN provider_attempt_count INTEGER NOT NULL DEFAULT 0,
    ADD CONSTRAINT causal_model_review_work_provider_attempts CHECK (provider_attempt_count >= 0);

-- Append-only lifecycle for every actual Terra route send. No prompt or credential is stored here.
CREATE TABLE causal_provider_route_attempt_events (
    attempt_id UUID NOT NULL,
    event_version SMALLINT NOT NULL,
    request_id UUID NOT NULL REFERENCES causal_model_review_requests (request_id),
    prompt_version VARCHAR(100) NOT NULL,
    provider VARCHAR(32) NOT NULL,
    provider_model VARCHAR(200) NOT NULL,
    route_ordinal INTEGER NOT NULL,
    status VARCHAR(24) NOT NULL,
    error_code VARCHAR(64),
    input_tokens INTEGER,
    output_tokens INTEGER,
    cached_input_tokens BIGINT,
    estimated_cost_usd NUMERIC(18, 9),
    latency_ms BIGINT,
    recorded_at TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (attempt_id, event_version),
    CONSTRAINT causal_provider_route_attempt_version CHECK (event_version IN (1, 2)),
    CONSTRAINT causal_provider_route_attempt_ordinal CHECK (route_ordinal > 0),
    CONSTRAINT causal_provider_route_attempt_status CHECK (
        status IN ('STARTED', 'COMPLETED', 'FAILED', 'OUTCOME_UNKNOWN')
    ),
    CONSTRAINT causal_provider_route_attempt_shape CHECK (
        (event_version = 1 AND status = 'STARTED' AND error_code IS NULL)
        OR (event_version = 2 AND status <> 'STARTED')
    ),
    CONSTRAINT causal_provider_route_attempt_tokens CHECK (
        (input_tokens IS NULL OR input_tokens >= 0)
        AND (output_tokens IS NULL OR output_tokens >= 0)
        AND (cached_input_tokens IS NULL OR cached_input_tokens >= 0)
        AND (latency_ms IS NULL OR latency_ms >= 0)
    )
);

CREATE INDEX causal_provider_route_attempt_request_idx
    ON causal_provider_route_attempt_events (request_id, recorded_at, attempt_id, event_version);

CREATE TRIGGER causal_provider_route_attempt_events_immutable
    BEFORE UPDATE OR DELETE ON causal_provider_route_attempt_events
    FOR EACH ROW EXECUTE FUNCTION validation_row_immutable();
