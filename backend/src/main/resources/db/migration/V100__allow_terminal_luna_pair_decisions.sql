ALTER TABLE causal_open_decisions
    ADD COLUMN luna_verdict JSONB,
    DROP CONSTRAINT causal_open_decision_tier,
    ADD CONSTRAINT causal_open_decision_tier CHECK (
        (authoritative_tier IN ('TERRA', 'SOL') AND luna_verdict IS NULL)
        OR (authoritative_tier = 'LUNA' AND luna_verdict IS NOT NULL));

CREATE UNIQUE INDEX causal_model_review_requests_luna_escalation_logical_key
    ON causal_model_review_requests (hypothesis_id, input_fingerprint, next_tier, admission_policy_version)
    WHERE admission_policy_version = 'luna-escalation-v1';

-- Keep previous audit decisions for history, without dispatching their unfinished sample.
WITH stopped AS (
    UPDATE causal_model_review_work work
    SET status='SUPERSEDED', claimed_until=NULL, completed_at=CURRENT_TIMESTAMP,
        updated_at=CURRENT_TIMESTAMP, last_error_code='RECALL_AUDIT_DISABLED'
    FROM causal_model_review_requests request
    WHERE request.request_id=work.request_id AND request.recall_audit
      AND work.status IN ('PENDING', 'CLAIMED', 'FAILED', 'BUDGET_BLOCKED')
    RETURNING work.request_id
), logged AS (
    INSERT INTO causal_model_review_scheduling_transitions (
        request_id, transition_version, state, reason_code, transitioned_at)
    SELECT request_id,
        COALESCE((SELECT MAX(history.transition_version) FROM causal_model_review_scheduling_transitions history
                  WHERE history.request_id=stopped.request_id), 0) + 1,
        'SUPERSEDED', 'RECALL_AUDIT_DISABLED', CURRENT_TIMESTAMP
    FROM stopped
    RETURNING request_id, transition_version, state, reason_code, transitioned_at
)
INSERT INTO causal_model_review_scheduling_current (request_id, transition_version, state, reason_code, updated_at)
SELECT request_id, transition_version, state, reason_code, transitioned_at FROM logged
ON CONFLICT (request_id) DO UPDATE
SET transition_version=EXCLUDED.transition_version, state=EXCLUDED.state,
    reason_code=EXCLUDED.reason_code, updated_at=EXCLUDED.updated_at;
