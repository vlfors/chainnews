-- A terminal provider failure is immutable evidence, but it must not permanently strand a hypothesis.
ALTER TABLE causal_model_review_requests
    ADD COLUMN review_generation INTEGER NOT NULL DEFAULT 1,
    ADD COLUMN redrive_of_request_id UUID REFERENCES causal_model_review_requests (request_id);

DROP INDEX causal_model_review_requests_decision_tier_key;
CREATE UNIQUE INDEX causal_model_review_requests_decision_tier_generation_key
    ON causal_model_review_requests (decision_id, next_tier, review_generation);

ALTER TABLE causal_model_review_work DROP CONSTRAINT causal_model_review_work_status;
ALTER TABLE causal_model_review_work ADD CONSTRAINT causal_model_review_work_status
    CHECK (status IN ('PENDING', 'CLAIMED', 'COMPLETED', 'FAILED', 'REDRIVEN'));
ALTER TABLE causal_model_review_work DROP CONSTRAINT causal_model_review_work_completed;
ALTER TABLE causal_model_review_work ADD CONSTRAINT causal_model_review_work_completed
    CHECK ((status IN ('COMPLETED', 'REDRIVEN')) = (completed_at IS NOT NULL));
ALTER TABLE causal_model_review_work
    ADD COLUMN next_redrive_at TIMESTAMPTZ,
    ADD COLUMN redrive_count INTEGER NOT NULL DEFAULT 0,
    ADD CONSTRAINT causal_model_review_work_redrive_count CHECK (redrive_count >= 0);

CREATE INDEX causal_model_review_work_redrive_idx
    ON causal_model_review_work (next_redrive_at, request_id)
    WHERE status = 'COMPLETED' AND next_redrive_at IS NOT NULL;
