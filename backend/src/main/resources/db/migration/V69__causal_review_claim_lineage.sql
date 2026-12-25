-- REL-106: append-only identity for every review-work lease acquisition.
-- Queue attempt_count remains mutable scheduling state; this table is diagnostic history.
CREATE TABLE causal_model_review_claim_attempts (
    claim_attempt_id UUID PRIMARY KEY,
    request_id UUID NOT NULL REFERENCES causal_model_review_requests (request_id),
    attempt_number INTEGER NOT NULL,
    parent_claim_attempt_id UUID REFERENCES causal_model_review_claim_attempts (claim_attempt_id),
    claim_reason VARCHAR(24) NOT NULL,
    claimed_at TIMESTAMPTZ NOT NULL,
    lease_until TIMESTAMPTZ NOT NULL,

    CONSTRAINT causal_model_review_claim_attempts_request_number UNIQUE (request_id, attempt_number),
    CONSTRAINT causal_model_review_claim_attempts_number CHECK (attempt_number > 0),
    CONSTRAINT causal_model_review_claim_attempts_reason CHECK (claim_reason IN ('PENDING', 'LEASE_RECOVERY')),
    CONSTRAINT causal_model_review_claim_attempts_parent CHECK (
        (attempt_number = 1 AND parent_claim_attempt_id IS NULL) OR attempt_number > 1
    )
);

CREATE INDEX causal_model_review_claim_attempts_request_idx
    ON causal_model_review_claim_attempts (request_id, attempt_number);

CREATE TRIGGER causal_model_review_claim_attempts_immutable
    BEFORE UPDATE OR DELETE ON causal_model_review_claim_attempts
    FOR EACH ROW EXECUTE FUNCTION validation_row_immutable();
