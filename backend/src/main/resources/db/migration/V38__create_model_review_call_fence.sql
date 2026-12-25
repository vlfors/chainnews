-- Durable call state prevents an automatic second paid call when a worker dies after dispatch.
CREATE TABLE causal_model_review_calls (
    call_id UUID PRIMARY KEY,
    request_id UUID NOT NULL REFERENCES causal_model_review_requests (request_id),
    hypothesis_id UUID NOT NULL,
    input_fingerprint CHAR(64) NOT NULL,
    model_tier VARCHAR(16) NOT NULL,
    prompt_version VARCHAR(100) NOT NULL,
    model VARCHAR(160) NOT NULL,
    status VARCHAR(16) NOT NULL,
    attempt_count INTEGER NOT NULL,
    response_text TEXT,
    input_tokens INTEGER,
    output_tokens INTEGER,
    cached_input_tokens BIGINT,
    latency_ms BIGINT,
    error_code VARCHAR(96),
    started_at TIMESTAMPTZ NOT NULL,
    completed_at TIMESTAMPTZ,
    updated_at TIMESTAMPTZ NOT NULL,

    CONSTRAINT causal_model_review_calls_semantic_key UNIQUE (
        hypothesis_id, input_fingerprint, model_tier, prompt_version
    ),
    CONSTRAINT causal_model_review_calls_tier CHECK (model_tier IN ('TERRA', 'SOL')),
    CONSTRAINT causal_model_review_calls_status CHECK (status IN ('STARTED', 'COMPLETED', 'FAILED')),
    CONSTRAINT causal_model_review_calls_attempts CHECK (attempt_count > 0),
    CONSTRAINT causal_model_review_calls_tokens CHECK (
        (input_tokens IS NULL OR input_tokens >= 0)
        AND (output_tokens IS NULL OR output_tokens >= 0)
        AND (cached_input_tokens IS NULL OR cached_input_tokens >= 0)
        AND (latency_ms IS NULL OR latency_ms >= 0)
    ),
    CONSTRAINT causal_model_review_calls_completion CHECK (
        (status = 'STARTED' AND completed_at IS NULL AND response_text IS NULL)
        OR (status = 'COMPLETED' AND completed_at IS NOT NULL AND response_text IS NOT NULL)
        OR (status = 'FAILED' AND completed_at IS NOT NULL AND error_code IS NOT NULL)
    )
);

CREATE INDEX causal_model_review_calls_request_idx ON causal_model_review_calls (request_id);
