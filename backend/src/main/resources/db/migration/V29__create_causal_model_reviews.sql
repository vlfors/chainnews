-- Append-only audit trail for Luna -> Terra -> Sol causal adjudication. PostgreSQL remains authoritative;
-- Neo4j receives a rebuildable projection in a later migration.
CREATE TABLE causal_model_reviews (
    review_id UUID PRIMARY KEY,
    hypothesis_id UUID NOT NULL,
    candidate_id UUID NOT NULL,
    analysis_id UUID NOT NULL,
    previous_review_id UUID REFERENCES causal_model_reviews (review_id),
    model_tier VARCHAR(16) NOT NULL,
    model VARCHAR(160) NOT NULL,
    prompt_version VARCHAR(100) NOT NULL,
    schema_version VARCHAR(100) NOT NULL,
    input_fingerprint CHAR(64) NOT NULL,
    outcome VARCHAR(32) NOT NULL,
    confidence DOUBLE PRECISION,
    escalation_reason_codes JSONB NOT NULL,
    decision_reason_codes JSONB NOT NULL,
    hard_block_codes JSONB NOT NULL,
    result JSONB NOT NULL,
    reviewed_at TIMESTAMPTZ NOT NULL,

    CONSTRAINT causal_model_reviews_idempotency_key UNIQUE (
        hypothesis_id, input_fingerprint, model_tier, prompt_version
    ),
    CONSTRAINT causal_model_reviews_tier CHECK (model_tier IN ('LUNA', 'TERRA', 'SOL')),
    CONSTRAINT causal_model_reviews_outcome CHECK (
        outcome IN ('LLM_ACCEPT', 'LLM_REJECT', 'LLM_UNRESOLVED', 'TECHNICAL_BLOCKED')
    ),
    CONSTRAINT causal_model_reviews_fingerprint CHECK (input_fingerprint ~ '^[0-9a-f]{64}$'),
    CONSTRAINT causal_model_reviews_confidence CHECK (confidence IS NULL OR (confidence >= 0 AND confidence <= 1)),
    CONSTRAINT causal_model_reviews_codes CHECK (
        jsonb_typeof(escalation_reason_codes) = 'array'
        AND jsonb_typeof(decision_reason_codes) = 'array'
        AND jsonb_typeof(hard_block_codes) = 'array'
        AND jsonb_typeof(result) = 'object'
        AND ((outcome = 'TECHNICAL_BLOCKED') = (jsonb_array_length(hard_block_codes) > 0))
    )
);

CREATE INDEX causal_model_reviews_hypothesis_reviewed_idx
    ON causal_model_reviews (hypothesis_id, reviewed_at DESC);

CREATE TRIGGER causal_model_reviews_immutable
    BEFORE UPDATE OR DELETE ON causal_model_reviews
    FOR EACH ROW EXECUTE FUNCTION validation_row_immutable();
