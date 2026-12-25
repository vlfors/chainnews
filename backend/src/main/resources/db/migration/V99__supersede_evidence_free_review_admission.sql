-- REL-159: v4 treated confidence in an UNDETERMINED assessment as causal evidence.
-- Requests are immutable audit records; only their unfinished mutable work is superseded.
-- Priority 60 was used exclusively by LUNA_STRONG_UNDETERMINED. A later material
-- generation may be admitted again under review-admission-v5-evidence-first.

CREATE TEMP TABLE rel159_superseded_review_work ON COMMIT DROP AS
SELECT work.request_id
FROM causal_model_review_work work
JOIN causal_model_review_requests request ON request.request_id = work.request_id
WHERE request.admission_policy_version = 'review-admission-v4-fact-inference-paths'
  AND request.admission_outcome = 'PRIMARY'
  AND request.admission_priority = 60
  AND work.status IN ('PENDING', 'CLAIMED', 'FAILED', 'BUDGET_BLOCKED');

UPDATE causal_model_review_work work
SET status = 'SUPERSEDED',
    claimed_until = NULL,
    completed_at = CURRENT_TIMESTAMP,
    updated_at = CURRENT_TIMESTAMP,
    last_error_code = 'ADMISSION_POLICY_V5_SUPERSEDED'
FROM rel159_superseded_review_work affected
WHERE work.request_id = affected.request_id;

INSERT INTO causal_model_review_scheduling_transitions (
    request_id, transition_version, state, reason_code, transitioned_at
)
SELECT affected.request_id,
       COALESCE((SELECT MAX(existing.transition_version)
                 FROM causal_model_review_scheduling_transitions existing
                 WHERE existing.request_id = affected.request_id), 0) + 1,
       'SUPERSEDED', 'ADMISSION_POLICY_V5_SUPERSEDED', CURRENT_TIMESTAMP
FROM rel159_superseded_review_work affected;

INSERT INTO causal_model_review_scheduling_current (
    request_id, transition_version, state, reason_code, updated_at
)
SELECT transition.request_id, transition.transition_version, transition.state,
       transition.reason_code, transition.transitioned_at
FROM causal_model_review_scheduling_transitions transition
JOIN rel159_superseded_review_work affected ON affected.request_id = transition.request_id
WHERE transition.reason_code = 'ADMISSION_POLICY_V5_SUPERSEDED'
ON CONFLICT (request_id) DO UPDATE
SET transition_version = EXCLUDED.transition_version,
    state = EXCLUDED.state,
    reason_code = EXCLUDED.reason_code,
    updated_at = EXCLUDED.updated_at;

-- One logical v5 review may be discovered through several candidate channels, but it is paid once.
-- The partial index avoids rewriting immutable historical requests from older policy generations.
CREATE UNIQUE INDEX causal_model_review_requests_v5_logical_key
    ON causal_model_review_requests (
        hypothesis_id, input_fingerprint, next_tier, admission_policy_version
    )
    WHERE admission_policy_version = 'review-admission-v5-evidence-first';
