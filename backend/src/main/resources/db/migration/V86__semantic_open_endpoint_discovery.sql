-- REL-124: explicit propositions and type-independent semantic retrieval share the open candidate lifecycle.
ALTER TABLE candidate_open_hypotheses DROP CONSTRAINT candidate_open_hypothesis_channel;
ALTER TABLE candidate_open_hypotheses ADD CONSTRAINT candidate_open_hypothesis_channel
    CHECK (discovery_channel IN ('EXPLICIT_PROPOSITION', 'SEMANTIC'));

ALTER TABLE causal_open_model_review_work DROP CONSTRAINT causal_open_review_status;
ALTER TABLE causal_open_model_review_work ADD CONSTRAINT causal_open_review_status
    CHECK (status IN ('READY','CLAIMED','COMPLETED','FAILED','BUDGET_BLOCKED'));

CREATE TABLE candidate_open_discovery_runs (
    run_id UUID PRIMARY KEY,
    target_endpoint_id UUID NOT NULL,
    channel VARCHAR(64) NOT NULL,
    corpus_watermark VARCHAR(128) NOT NULL,
    audit_limit INTEGER NOT NULL,
    selection_limit INTEGER NOT NULL,
    minimum_score DOUBLE PRECISION NOT NULL,
    considered_count INTEGER NOT NULL,
    eligible_count INTEGER NOT NULL,
    completion_code VARCHAR(64) NOT NULL,
    correlation_id UUID NOT NULL,
    created_at TIMESTAMPTZ NOT NULL,
    CONSTRAINT candidate_open_discovery_run_channel CHECK (channel='SEMANTIC'),
    CONSTRAINT candidate_open_discovery_run_counts CHECK (
        audit_limit >= 0 AND selection_limit > 0 AND considered_count >= 0
        AND eligible_count >= 0 AND eligible_count <= considered_count),
    CONSTRAINT candidate_open_discovery_run_score CHECK (minimum_score BETWEEN -1 AND 1)
);

CREATE TABLE candidate_open_discovery_results (
    run_id UUID NOT NULL REFERENCES candidate_open_discovery_runs(run_id),
    source_endpoint_id UUID NOT NULL,
    target_endpoint_id UUID NOT NULL,
    source_event_id UUID,
    target_event_id UUID,
    channel VARCHAR(64) NOT NULL,
    rank INTEGER NOT NULL,
    score DOUBLE PRECISION NOT NULL,
    state VARCHAR(32) NOT NULL,
    reason_code VARCHAR(64) NOT NULL,
    PRIMARY KEY (run_id,source_endpoint_id,target_endpoint_id,channel),
    CONSTRAINT candidate_open_discovery_result_distinct CHECK (source_endpoint_id<>target_endpoint_id),
    CONSTRAINT candidate_open_discovery_result_rank CHECK (rank > 0),
    CONSTRAINT candidate_open_discovery_result_score CHECK (score BETWEEN -1 AND 1),
    CONSTRAINT candidate_open_discovery_result_state CHECK (
        state IN ('FOUND_SELECTED','FOUND_RANKED_OUT'))
);

-- REL-115/REL-118: validation's durable ordering fence for open-decision/invalidation delivery.
CREATE TABLE validation_open_hypothesis_versions (
    open_hypothesis_id UUID PRIMARY KEY,
    hypothesis_version BIGINT NOT NULL,
    current_analysis_id UUID,
    state VARCHAR(32) NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL,
    CONSTRAINT validation_open_hypothesis_version_positive CHECK (hypothesis_version > 0),
    CONSTRAINT validation_open_hypothesis_state CHECK (state IN ('DECISION','INVALIDATED')),
    CONSTRAINT validation_open_hypothesis_decision_analysis CHECK (
        state <> 'DECISION' OR current_analysis_id IS NOT NULL)
);

INSERT INTO validation_open_hypothesis_versions(
    open_hypothesis_id,hypothesis_version,current_analysis_id,state,updated_at)
SELECT DISTINCT ON (open_decision.hypothesis_id)
    open_decision.hypothesis_id,assessment.hypothesis_version,open_decision.analysis_id,'DECISION',open_decision.decided_at
FROM causal_open_decisions open_decision
JOIN causal_open_hypothesis_assessments assessment ON assessment.analysis_id=open_decision.analysis_id
JOIN causal_decisions validation_decision ON validation_decision.analysis_id=open_decision.analysis_id
ORDER BY open_decision.hypothesis_id,assessment.hypothesis_version DESC,open_decision.decided_at DESC;
