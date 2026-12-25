-- REL-122/125: durable hydration and analysis workers for mention-capable hypotheses.

ALTER TABLE causal_open_candidate_intake
    DROP CONSTRAINT causal_open_candidate_state,
    ADD COLUMN hypothesis_id UUID,
    ADD COLUMN attempt_count INTEGER NOT NULL DEFAULT 0,
    ADD COLUMN available_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    ADD COLUMN claimed_until TIMESTAMPTZ,
    ADD COLUMN last_error_code VARCHAR(64),
    ADD COLUMN completed_at TIMESTAMPTZ,
    ADD CONSTRAINT causal_open_candidate_attempts CHECK (attempt_count >= 0),
    ADD CONSTRAINT causal_open_candidate_state CHECK (processing_state IN (
        'AWAITING_ENDPOINT_SNAPSHOT', 'HYDRATING', 'REGISTERED', 'RETIRED', 'FAILED'
    ));

CREATE INDEX causal_open_candidate_hydration_idx
    ON causal_open_candidate_intake (processing_state, available_at, updated_at);

ALTER TABLE causal_open_hypothesis_work
    ADD COLUMN attempt_count INTEGER NOT NULL DEFAULT 0,
    ADD COLUMN available_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    ADD COLUMN claimed_until TIMESTAMPTZ,
    ADD COLUMN claim_token UUID,
    ADD COLUMN provider_dispatched_at TIMESTAMPTZ,
    ADD COLUMN last_error_code VARCHAR(64),
    ADD COLUMN completion_code VARCHAR(64),
    ADD COLUMN completed_at TIMESTAMPTZ,
    ADD CONSTRAINT causal_open_hypothesis_work_attempts CHECK (attempt_count >= 0),
    ADD CONSTRAINT causal_open_hypothesis_work_claim CHECK (
        (status = 'CLAIMED' AND claimed_until IS NOT NULL AND claim_token IS NOT NULL)
        OR (status <> 'CLAIMED' AND claimed_until IS NULL AND claim_token IS NULL)
    );

CREATE INDEX causal_open_hypothesis_work_ready_idx
    ON causal_open_hypothesis_work (status, available_at, registered_at);

CREATE TABLE causal_open_hypothesis_assessments (
    analysis_id UUID PRIMARY KEY,
    hypothesis_id UUID NOT NULL,
    hypothesis_version BIGINT NOT NULL,
    paid_work_key CHAR(64) NOT NULL UNIQUE,
    input_fingerprint CHAR(64) NOT NULL,
    assessment JSONB NOT NULL,
    provider_call JSONB NOT NULL,
    completed_at TIMESTAMPTZ NOT NULL,
    FOREIGN KEY (hypothesis_id, hypothesis_version)
        REFERENCES causal_open_hypothesis_versions(hypothesis_id, hypothesis_version),
    CONSTRAINT causal_open_assessment_hashes CHECK (
        paid_work_key ~ '^[0-9a-f]{64}$' AND input_fingerprint ~ '^[0-9a-f]{64}$')
);

CREATE TRIGGER causal_open_hypothesis_assessments_immutable
    BEFORE UPDATE OR DELETE ON causal_open_hypothesis_assessments
    FOR EACH ROW EXECUTE FUNCTION validation_row_immutable();
