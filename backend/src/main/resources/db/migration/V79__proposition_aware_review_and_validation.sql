-- REL-126: one immutable dossier across Luna/Terra/Sol and endpoint-aware validation.

ALTER TABLE causal_open_hypothesis_assessments
    ADD COLUMN dossier_fingerprint CHAR(64),
    ADD COLUMN dossier JSONB,
    ADD COLUMN verification JSONB,
    ADD CONSTRAINT causal_open_assessment_dossier_hash CHECK (
        dossier_fingerprint IS NULL OR dossier_fingerprint ~ '^[0-9a-f]{64}$'),
    ADD CONSTRAINT causal_open_assessment_dossier_complete CHECK (
        (dossier_fingerprint IS NULL AND dossier IS NULL AND verification IS NULL)
        OR (dossier_fingerprint IS NOT NULL AND dossier IS NOT NULL AND verification IS NOT NULL));

CREATE TABLE causal_open_model_review_work (
    review_id UUID PRIMARY KEY,
    analysis_id UUID NOT NULL REFERENCES causal_open_hypothesis_assessments(analysis_id),
    hypothesis_id UUID NOT NULL,
    hypothesis_version BIGINT NOT NULL,
    tier VARCHAR(8) NOT NULL,
    previous_review_id UUID,
    status VARCHAR(16) NOT NULL DEFAULT 'READY',
    attempt_count INTEGER NOT NULL DEFAULT 0,
    available_at TIMESTAMPTZ NOT NULL,
    claimed_until TIMESTAMPTZ,
    claim_token UUID,
    provider_dispatched_at TIMESTAMPTZ,
    last_error_code VARCHAR(64),
    registered_at TIMESTAMPTZ NOT NULL,
    completed_at TIMESTAMPTZ,
    UNIQUE (analysis_id, tier),
    CONSTRAINT causal_open_review_tier CHECK (tier IN ('TERRA', 'SOL')),
    CONSTRAINT causal_open_review_status CHECK (status IN ('READY', 'CLAIMED', 'COMPLETED', 'FAILED')),
    CONSTRAINT causal_open_review_attempts CHECK (attempt_count >= 0),
    CONSTRAINT causal_open_review_previous CHECK (
        (tier='TERRA' AND previous_review_id IS NULL) OR (tier='SOL' AND previous_review_id IS NOT NULL)),
    CONSTRAINT causal_open_review_claim CHECK (
        (status='CLAIMED' AND claimed_until IS NOT NULL AND claim_token IS NOT NULL)
        OR (status<>'CLAIMED' AND claimed_until IS NULL AND claim_token IS NULL))
);

CREATE INDEX causal_open_model_review_ready_idx
    ON causal_open_model_review_work(status, available_at, registered_at);

CREATE TABLE causal_open_model_reviews (
    review_id UUID PRIMARY KEY REFERENCES causal_open_model_review_work(review_id),
    analysis_id UUID NOT NULL,
    tier VARCHAR(8) NOT NULL,
    dossier_fingerprint CHAR(64) NOT NULL,
    verdict JSONB NOT NULL,
    input_tokens INTEGER,
    output_tokens INTEGER,
    cached_input_tokens BIGINT,
    latency_ms BIGINT NOT NULL,
    completed_at TIMESTAMPTZ NOT NULL,
    UNIQUE (analysis_id, tier),
    CONSTRAINT causal_open_model_review_hash CHECK (dossier_fingerprint ~ '^[0-9a-f]{64}$'),
    CONSTRAINT causal_open_model_review_usage CHECK (
        (input_tokens IS NULL OR input_tokens >= 0) AND (output_tokens IS NULL OR output_tokens >= 0)
        AND (cached_input_tokens IS NULL OR cached_input_tokens >= 0) AND latency_ms >= 0)
);

CREATE TABLE causal_open_decisions (
    analysis_id UUID PRIMARY KEY REFERENCES causal_open_hypothesis_assessments(analysis_id),
    hypothesis_id UUID NOT NULL,
    authoritative_tier VARCHAR(8) NOT NULL,
    outcome VARCHAR(32) NOT NULL,
    relation_type VARCHAR(32),
    publishable BOOLEAN NOT NULL,
    publication_reason VARCHAR(64) NOT NULL,
    dossier_fingerprint CHAR(64) NOT NULL,
    decided_at TIMESTAMPTZ NOT NULL,
    CONSTRAINT causal_open_decision_tier CHECK (authoritative_tier IN ('TERRA', 'SOL')),
    CONSTRAINT causal_open_decision_hash CHECK (dossier_fingerprint ~ '^[0-9a-f]{64}$')
);

CREATE TRIGGER causal_open_model_reviews_immutable
    BEFORE UPDATE OR DELETE ON causal_open_model_reviews
    FOR EACH ROW EXECUTE FUNCTION validation_row_immutable();
CREATE TRIGGER causal_open_decisions_immutable
    BEFORE UPDATE OR DELETE ON causal_open_decisions
    FOR EACH ROW EXECUTE FUNCTION validation_row_immutable();
