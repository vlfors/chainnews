-- Causal Analysis: inbox, candidate lifecycle, target-group work state, immutable
-- batches/attempts/results and the exact group-input cache. Results are analytical
-- artefacts; nothing here represents an accepted causal relation.

CREATE TABLE causal_analysis_inbox (
    message_id UUID PRIMARY KEY,
    message_type VARCHAR(64) NOT NULL,
    received_at TIMESTAMPTZ NOT NULL
);

CREATE TABLE causal_analysis_candidates (
    candidate_id UUID PRIMARY KEY,
    source_event_id UUID NOT NULL,
    target_event_id UUID NOT NULL,
    lifecycle_version BIGINT NOT NULL,
    evaluation_fingerprint CHAR(64) NOT NULL,
    status VARCHAR(16) NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL,

    CONSTRAINT causal_analysis_candidates_direction CHECK (source_event_id <> target_event_id),
    CONSTRAINT causal_analysis_candidates_version CHECK (lifecycle_version > 0),
    CONSTRAINT causal_analysis_candidates_hash CHECK (evaluation_fingerprint ~ '^[0-9a-f]{64}$'),
    CONSTRAINT causal_analysis_candidates_status CHECK (status IN ('ACTIVE', 'STALE'))
);

-- One immutable payload per candidate lifecycle version.
CREATE TABLE causal_candidate_lifecycle (
    candidate_id UUID NOT NULL,
    lifecycle_version BIGINT NOT NULL,
    evaluation_fingerprint CHAR(64) NOT NULL,
    message_type VARCHAR(16) NOT NULL,
    payload_fingerprint CHAR(64) NOT NULL,
    received_at TIMESTAMPTZ NOT NULL,

    CONSTRAINT causal_candidate_lifecycle_pk PRIMARY KEY (candidate_id, lifecycle_version),
    CONSTRAINT causal_candidate_lifecycle_version CHECK (lifecycle_version > 0),
    CONSTRAINT causal_candidate_lifecycle_type CHECK (message_type IN ('SELECTED', 'INVALIDATED')),
    CONSTRAINT causal_candidate_lifecycle_hash CHECK (
        evaluation_fingerprint ~ '^[0-9a-f]{64}$' AND payload_fingerprint ~ '^[0-9a-f]{64}$'
    )
);

CREATE TABLE causal_target_groups (
    group_id UUID PRIMARY KEY,
    target_event_id UUID NOT NULL,
    run_id UUID NOT NULL,
    target_generation BIGINT NOT NULL,
    selected_set_fingerprint CHAR(64) NOT NULL,
    selected_count INTEGER NOT NULL,
    manifest JSONB NOT NULL,
    origin VARCHAR(16) NOT NULL,
    status VARCHAR(16) NOT NULL,
    ready_at TIMESTAMPTZ NOT NULL,
    available_at TIMESTAMPTZ NOT NULL,
    claimed_until TIMESTAMPTZ,
    attempt_count INTEGER NOT NULL DEFAULT 0,
    last_error_code VARCHAR(64),
    group_result JSONB,
    created_at TIMESTAMPTZ NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL,

    CONSTRAINT causal_target_groups_generation_key UNIQUE (target_event_id, target_generation),
    CONSTRAINT causal_target_groups_semantic_key UNIQUE (target_event_id, run_id, selected_set_fingerprint),
    CONSTRAINT causal_target_groups_generation CHECK (target_generation > 0),
    CONSTRAINT causal_target_groups_hash CHECK (selected_set_fingerprint ~ '^[0-9a-f]{64}$'),
    CONSTRAINT causal_target_groups_manifest CHECK (
        jsonb_typeof(manifest) = 'object'
        AND jsonb_array_length(manifest -> 'pairs') = selected_count
        AND manifest ->> 'selectedSetFingerprint' = selected_set_fingerprint
    ),
    CONSTRAINT causal_target_groups_origin CHECK (origin IN ('ONLINE', 'BACKFILL')),
    CONSTRAINT causal_target_groups_status CHECK (
        status IN ('READY', 'CLAIMED', 'COMPLETED', 'SUPERSEDED', 'FAILED')
    ),
    CONSTRAINT causal_target_groups_claim CHECK ((status = 'CLAIMED') = (claimed_until IS NOT NULL)),
    CONSTRAINT causal_target_groups_attempts CHECK (attempt_count >= 0)
);

CREATE INDEX causal_target_groups_ready_idx
    ON causal_target_groups (ready_at, target_event_id, run_id)
    WHERE status IN ('READY', 'CLAIMED');

CREATE TABLE causal_target_state (
    target_event_id UUID PRIMARY KEY,
    current_generation BIGINT NOT NULL,
    current_group_id UUID NOT NULL REFERENCES causal_target_groups (group_id),
    updated_at TIMESTAMPTZ NOT NULL
);

CREATE TABLE causal_group_pairs (
    group_id UUID NOT NULL REFERENCES causal_target_groups (group_id),
    candidate_id UUID NOT NULL,
    lifecycle_version BIGINT NOT NULL,
    evaluation_fingerprint CHAR(64) NOT NULL,
    source_event_id UUID NOT NULL,
    rank INTEGER NOT NULL,
    status VARCHAR(16) NOT NULL,
    route VARCHAR(16) NOT NULL,
    redrive_count INTEGER NOT NULL DEFAULT 0,
    quality_hints JSONB NOT NULL DEFAULT '[]'::jsonb,
    standard_draft JSONB,
    last_error_code VARCHAR(64),
    analysis_id UUID,

    CONSTRAINT causal_group_pairs_pk PRIMARY KEY (group_id, candidate_id),
    CONSTRAINT causal_group_pairs_source_key UNIQUE (group_id, source_event_id),
    CONSTRAINT causal_group_pairs_status CHECK (status IN ('PENDING', 'COMPLETED', 'STALE', 'FAILED')),
    CONSTRAINT causal_group_pairs_route CHECK (route IN ('STANDARD', 'PREMIUM')),
    CONSTRAINT causal_group_pairs_completed CHECK ((status = 'COMPLETED') = (analysis_id IS NOT NULL)),
    CONSTRAINT causal_group_pairs_counts CHECK (redrive_count >= 0 AND lifecycle_version > 0 AND rank > 0)
);

CREATE TABLE causal_analysis_batches (
    batch_id UUID PRIMARY KEY,
    batch_fingerprint CHAR(64) NOT NULL,
    route VARCHAR(16) NOT NULL,
    composition JSONB NOT NULL,
    local_refs JSONB NOT NULL,
    estimated_input_tokens BIGINT NOT NULL,
    estimated_output_tokens BIGINT NOT NULL,
    created_at TIMESTAMPTZ NOT NULL,

    CONSTRAINT causal_analysis_batches_hash CHECK (batch_fingerprint ~ '^[0-9a-f]{64}$'),
    CONSTRAINT causal_analysis_batches_route CHECK (route IN ('STANDARD', 'PREMIUM')),
    CONSTRAINT causal_analysis_batches_tokens CHECK (estimated_input_tokens > 0 AND estimated_output_tokens > 0)
);

CREATE TABLE causal_analysis_batch_executions (
    batch_id UUID PRIMARY KEY REFERENCES causal_analysis_batches (batch_id),
    status VARCHAR(16) NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL,

    CONSTRAINT causal_analysis_batch_executions_status CHECK (
        status IN ('ASSEMBLED', 'RUNNING', 'COMPLETED', 'PARTIAL', 'FAILED')
    )
);

CREATE TABLE causal_analysis_batch_items (
    batch_id UUID NOT NULL REFERENCES causal_analysis_batches (batch_id),
    group_id UUID NOT NULL REFERENCES causal_target_groups (group_id),
    candidate_id UUID NOT NULL,
    lifecycle_version BIGINT NOT NULL,
    active BOOLEAN NOT NULL,
    item_status VARCHAR(16) NOT NULL,

    CONSTRAINT causal_analysis_batch_items_pk PRIMARY KEY (batch_id, candidate_id),
    CONSTRAINT causal_analysis_batch_items_status CHECK (
        item_status IN ('PENDING', 'COMPLETED', 'INVALID', 'STALE', 'FAILED', 'ESCALATED')
    )
);

-- One candidate evaluation is never part of two active batches.
CREATE UNIQUE INDEX causal_analysis_batch_items_active_key
    ON causal_analysis_batch_items (candidate_id, lifecycle_version) WHERE active;

CREATE TABLE causal_analysis_attempts (
    attempt_id UUID PRIMARY KEY,
    batch_id UUID NOT NULL REFERENCES causal_analysis_batches (batch_id),
    route VARCHAR(16) NOT NULL,
    status VARCHAR(24) NOT NULL,
    provider VARCHAR(100),
    model VARCHAR(255),
    input_tokens INTEGER,
    output_tokens INTEGER,
    cached_input_tokens BIGINT,
    latency_ms BIGINT,
    finish_reason VARCHAR(64),
    request_fingerprint CHAR(64),
    response_fingerprint CHAR(64),
    repaired BOOLEAN NOT NULL DEFAULT FALSE,
    error_code VARCHAR(64),
    raw_response TEXT,
    created_at TIMESTAMPTZ NOT NULL,

    CONSTRAINT causal_analysis_attempts_status CHECK (
        status IN ('SUCCEEDED', 'PARTIAL', 'ESCALATED', 'INVALID_ENVELOPE', 'PROVIDER_FAILED')
    )
);

CREATE TABLE causal_analysis_results (
    analysis_id UUID PRIMARY KEY,
    batch_id UUID REFERENCES causal_analysis_batches (batch_id),
    group_id UUID NOT NULL REFERENCES causal_target_groups (group_id),
    candidate_id UUID NOT NULL,
    candidate_lifecycle_version BIGINT NOT NULL,
    evaluation_fingerprint CHAR(64) NOT NULL,
    source_event_id UUID NOT NULL,
    target_event_id UUID NOT NULL,
    analysis_version VARCHAR(100) NOT NULL,
    group_input_fingerprint CHAR(64) NOT NULL,
    input_fingerprint CHAR(64) NOT NULL,
    quality_status VARCHAR(16) NOT NULL,
    conclusion VARCHAR(32) NOT NULL,
    temporal_plausibility VARCHAR(16) NOT NULL,
    analyzer_version VARCHAR(100) NOT NULL,
    reused_from_analysis_id UUID REFERENCES causal_analysis_results (analysis_id),
    result JSONB NOT NULL,
    completed_at TIMESTAMPTZ NOT NULL,

    CONSTRAINT causal_analysis_results_semantic_key UNIQUE (
        candidate_id, candidate_lifecycle_version, evaluation_fingerprint, analysis_version, input_fingerprint
    ),
    CONSTRAINT causal_analysis_results_direction CHECK (source_event_id <> target_event_id),
    CONSTRAINT causal_analysis_results_hash CHECK (
        evaluation_fingerprint ~ '^[0-9a-f]{64}$'
        AND group_input_fingerprint ~ '^[0-9a-f]{64}$'
        AND input_fingerprint ~ '^[0-9a-f]{64}$'
    ),
    CONSTRAINT causal_analysis_results_quality CHECK (quality_status IN ('PASSED', 'DEGRADED', 'DETERMINISTIC')),
    CONSTRAINT causal_analysis_results_header CHECK (
        jsonb_typeof(result) = 'object'
        AND (result ->> 'analysisId')::uuid = analysis_id
        AND (result ->> 'candidateId')::uuid = candidate_id
        AND (result ->> 'candidateLifecycleVersion')::bigint = candidate_lifecycle_version
        AND result ->> 'evaluationFingerprint' = evaluation_fingerprint
        AND result ->> 'inputFingerprint' = input_fingerprint
        AND result #>> '{assessment,conclusion}' = conclusion
    )
);

CREATE FUNCTION causal_analysis_results_immutable() RETURNS trigger AS $$
BEGIN
    RAISE EXCEPTION 'causal analysis results are immutable';
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER causal_analysis_results_no_update
    BEFORE UPDATE ON causal_analysis_results
    FOR EACH ROW EXECUTE FUNCTION causal_analysis_results_immutable();

-- Exact route-independent group input -> pair result.
CREATE TABLE causal_group_cache (
    group_input_fingerprint CHAR(64) NOT NULL,
    source_event_id UUID NOT NULL,
    evaluation_fingerprint CHAR(64) NOT NULL,
    analysis_id UUID NOT NULL REFERENCES causal_analysis_results (analysis_id),

    CONSTRAINT causal_group_cache_pk PRIMARY KEY (group_input_fingerprint, source_event_id, evaluation_fingerprint)
);

CREATE TABLE causal_bootstrap_state (
    singleton BOOLEAN PRIMARY KEY DEFAULT TRUE,
    completed_at TIMESTAMPTZ NOT NULL,

    CONSTRAINT causal_bootstrap_state_singleton CHECK (singleton)
);
