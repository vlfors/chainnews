-- Durable inbox for the safe validation context used by Terra/Sol adjudication.
CREATE TABLE causal_model_review_requests (
    request_id UUID PRIMARY KEY,
    decision_id UUID NOT NULL,
    hypothesis_id UUID NOT NULL,
    analysis_id UUID NOT NULL,
    candidate_id UUID NOT NULL,
    source_event_id UUID NOT NULL,
    target_event_id UUID NOT NULL,
    previous_review_id UUID REFERENCES causal_model_reviews (review_id),
    input_fingerprint CHAR(64) NOT NULL,
    next_tier VARCHAR(16) NOT NULL,
    escalation_reason_codes JSONB NOT NULL,
    verification_report JSONB NOT NULL,
    status VARCHAR(32) NOT NULL,
    requested_at TIMESTAMPTZ NOT NULL,

    CONSTRAINT causal_model_review_requests_direction CHECK (source_event_id <> target_event_id),
    CONSTRAINT causal_model_review_requests_fingerprint CHECK (input_fingerprint ~ '^[0-9a-f]{64}$'),
    CONSTRAINT causal_model_review_requests_tier CHECK (next_tier IN ('TERRA', 'SOL')),
    CONSTRAINT causal_model_review_requests_status CHECK (status IN ('PENDING', 'TECHNICAL_BLOCKED')),
    CONSTRAINT causal_model_review_requests_payload CHECK (
        jsonb_typeof(escalation_reason_codes) = 'array'
        AND jsonb_array_length(escalation_reason_codes) > 0
        AND jsonb_typeof(verification_report) = 'object'
    )
);

-- One validation decision can lead to one Terra and, only if unresolved, one Sol review.
CREATE UNIQUE INDEX causal_model_review_requests_decision_tier_key
    ON causal_model_review_requests (decision_id, next_tier);

CREATE INDEX causal_model_review_requests_pending_idx
    ON causal_model_review_requests (requested_at)
    WHERE status = 'PENDING';

CREATE TRIGGER causal_model_review_requests_immutable
    BEFORE UPDATE OR DELETE ON causal_model_review_requests
    FOR EACH ROW EXECUTE FUNCTION validation_row_immutable();
