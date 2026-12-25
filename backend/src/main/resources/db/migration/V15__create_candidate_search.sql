CREATE TABLE event_candidate_facts_state (
    event_id UUID PRIMARY KEY REFERENCES events(id),
    event_facts_version BIGINT NOT NULL,
    facts_fingerprint CHAR(64) NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT event_candidate_facts_version_positive CHECK (event_facts_version > 0),
    CONSTRAINT event_candidate_facts_hash CHECK (facts_fingerprint ~ '^[0-9a-f]{64}$')
);

CREATE TABLE candidate_event_facts (
    event_id UUID PRIMARY KEY,
    event_facts_version BIGINT NOT NULL,
    membership_version BIGINT NOT NULL,
    snapshot_version BIGINT NOT NULL,
    facts_fingerprint CHAR(64) NOT NULL,
    canonical_type VARCHAR(64) NOT NULL,
    time_start TIMESTAMPTZ,
    time_end_exclusive TIMESTAMPTZ,
    time_granularity VARCHAR(16) NOT NULL,
    lifecycle_status VARCHAR(16) NOT NULL,
    consistency_status VARCHAR(16) NOT NULL,
    identity_status VARCHAR(16) NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT candidate_event_facts_versions CHECK (
        event_facts_version > 0 AND membership_version >= 0 AND snapshot_version > 0
    ),
    CONSTRAINT candidate_event_facts_hash CHECK (facts_fingerprint ~ '^[0-9a-f]{64}$'),
    CONSTRAINT candidate_event_facts_interval CHECK (
        time_end_exclusive IS NULL OR time_start < time_end_exclusive
    ),
    CONSTRAINT candidate_event_facts_granularity CHECK (
        time_granularity IN ('INSTANT', 'DAY', 'MONTH', 'YEAR', 'UNKNOWN')
    ),
    CONSTRAINT candidate_event_facts_lifecycle CHECK (
        lifecycle_status IN ('PLANNED', 'ONGOING', 'OCCURRED', 'UNKNOWN')
    ),
    CONSTRAINT candidate_event_facts_consistency CHECK (
        consistency_status IN ('CONSISTENT', 'INCONSISTENT')
    ),
    CONSTRAINT candidate_event_facts_identity CHECK (
        identity_status IN ('CONFIRMED', 'PROVISIONAL')
    )
);

CREATE INDEX candidate_event_facts_retrieval_idx ON candidate_event_facts (
    lifecycle_status, consistency_status, identity_status, canonical_type, time_start, event_id
);
CREATE INDEX candidate_event_facts_time_idx ON candidate_event_facts (time_start, time_end_exclusive, event_id);
CREATE INDEX candidate_event_facts_version_idx ON candidate_event_facts (event_id, event_facts_version, facts_fingerprint);

CREATE TABLE candidate_event_entities (
    event_id UUID NOT NULL REFERENCES candidate_event_facts(event_id) ON DELETE CASCADE,
    event_facts_version BIGINT NOT NULL,
    entity_id UUID NOT NULL,
    entity_policy_key CHAR(64) NOT NULL,
    entity_key_version INTEGER NOT NULL,
    entity_role VARCHAR(64) NOT NULL,
    provisional BOOLEAN NOT NULL,
    PRIMARY KEY (event_id, entity_id, entity_role),
    CONSTRAINT candidate_event_entities_version_positive CHECK (event_facts_version > 0),
    CONSTRAINT candidate_event_entities_key CHECK (entity_policy_key ~ '^[0-9a-f]{64}$'),
    CONSTRAINT candidate_event_entities_key_version CHECK (entity_key_version > 0)
);
CREATE INDEX candidate_event_entities_lookup_idx ON candidate_event_entities (entity_id, provisional, event_id);
CREATE INDEX candidate_event_entities_event_version_idx ON candidate_event_entities (event_id, event_facts_version);

CREATE TABLE candidate_configuration_state (
    singleton BOOLEAN PRIMARY KEY DEFAULT TRUE CHECK (singleton),
    config_generation BIGINT NOT NULL,
    config_fingerprint CHAR(64) NOT NULL,
    config_snapshot JSONB NOT NULL,
    activated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT candidate_configuration_generation_positive CHECK (config_generation > 0),
    CONSTRAINT candidate_configuration_hash CHECK (config_fingerprint ~ '^[0-9a-f]{64}$'),
    CONSTRAINT candidate_configuration_snapshot_object CHECK (jsonb_typeof(config_snapshot) = 'object')
);

CREATE TABLE candidate_target_state (
    target_event_id UUID PRIMARY KEY REFERENCES candidate_event_facts(event_id),
    dirty_revision BIGINT NOT NULL DEFAULT 1,
    processed_revision BIGINT NOT NULL DEFAULT 0,
    active_run_id UUID,
    applied_config_generation BIGINT,
    applied_config_fingerprint CHAR(64),
    attempt_count INTEGER NOT NULL DEFAULT 0,
    next_attempt_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    last_error_code VARCHAR(64),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT candidate_target_revisions CHECK (
        dirty_revision > 0 AND processed_revision >= 0 AND processed_revision <= dirty_revision
    ),
    CONSTRAINT candidate_target_attempts CHECK (attempt_count >= 0),
    CONSTRAINT candidate_target_applied_shape CHECK (
        (applied_config_generation IS NULL AND applied_config_fingerprint IS NULL)
        OR (applied_config_generation > 0 AND applied_config_fingerprint ~ '^[0-9a-f]{64}$')
    )
);
CREATE INDEX candidate_target_dirty_idx ON candidate_target_state (next_attempt_at, target_event_id)
    WHERE dirty_revision > processed_revision;

CREATE TABLE candidate_search_runs (
    run_id UUID PRIMARY KEY,
    target_event_id UUID NOT NULL REFERENCES candidate_event_facts(event_id),
    dirty_revision BIGINT NOT NULL,
    target_event_facts_version BIGINT NOT NULL,
    target_membership_version BIGINT NOT NULL,
    target_snapshot_version BIGINT NOT NULL,
    target_facts_fingerprint CHAR(64) NOT NULL,
    config_generation BIGINT NOT NULL,
    search_version VARCHAR(100) NOT NULL,
    config_fingerprint CHAR(64) NOT NULL,
    pool_fingerprint CHAR(64) NOT NULL,
    config_snapshot JSONB NOT NULL,
    pool_size_before INTEGER NOT NULL,
    pool_size_after INTEGER NOT NULL,
    pool_truncated BOOLEAN NOT NULL,
    selected_count INTEGER NOT NULL,
    retained_not_selected_count INTEGER NOT NULL,
    ineligible_counts JSONB NOT NULL,
    correlation_id UUID NOT NULL,
    causation_id UUID NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT candidate_search_runs_target_revision_key UNIQUE (target_event_id, dirty_revision),
    CONSTRAINT candidate_search_runs_run_target_key UNIQUE (run_id, target_event_id),
    CONSTRAINT candidate_search_runs_versions CHECK (
        dirty_revision > 0 AND target_event_facts_version > 0
        AND target_membership_version >= 0 AND target_snapshot_version > 0
        AND config_generation > 0
    ),
    CONSTRAINT candidate_search_runs_pool_counts CHECK (
        pool_size_before >= 0 AND pool_size_after >= 0 AND pool_size_after <= pool_size_before
        AND selected_count >= 0 AND selected_count <= pool_size_after
        AND retained_not_selected_count >= 0
    ),
    CONSTRAINT candidate_search_runs_hashes CHECK (
        target_facts_fingerprint ~ '^[0-9a-f]{64}$'
        AND config_fingerprint ~ '^[0-9a-f]{64}$'
        AND pool_fingerprint ~ '^[0-9a-f]{64}$'
    ),
    CONSTRAINT candidate_search_runs_json CHECK (
        jsonb_typeof(config_snapshot) = 'object' AND jsonb_typeof(ineligible_counts) = 'object'
    )
);

ALTER TABLE candidate_target_state ADD CONSTRAINT candidate_target_active_run_fk
    FOREIGN KEY (active_run_id, target_event_id)
    REFERENCES candidate_search_runs(run_id, target_event_id);

CREATE TABLE candidate_selection_results (
    run_id UUID NOT NULL,
    source_event_id UUID NOT NULL REFERENCES candidate_event_facts(event_id),
    target_event_id UUID NOT NULL REFERENCES candidate_event_facts(event_id),
    selection_status VARCHAR(16) NOT NULL,
    rank INTEGER,
    evaluation_fingerprint CHAR(64) NOT NULL,
    source_event_facts_version BIGINT NOT NULL,
    source_membership_version BIGINT NOT NULL,
    source_snapshot_version BIGINT NOT NULL,
    source_facts_fingerprint CHAR(64) NOT NULL,
    score DOUBLE PRECISION,
    temporal_proximity_score DOUBLE PRECISION,
    entity_overlap_score DOUBLE PRECISION,
    type_compatibility_score DOUBLE PRECISION,
    shared_entity_count INTEGER,
    time_distance_seconds BIGINT,
    reason_codes JSONB NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (run_id, source_event_id),
    CONSTRAINT candidate_selection_run_target_fk
        FOREIGN KEY (run_id, target_event_id)
        REFERENCES candidate_search_runs(run_id, target_event_id),
    CONSTRAINT candidate_selection_not_self CHECK (source_event_id <> target_event_id),
    CONSTRAINT candidate_selection_status CHECK (selection_status IN ('SELECTED', 'NOT_SELECTED')),
    CONSTRAINT candidate_selection_rank_shape CHECK (
        (selection_status = 'SELECTED' AND rank IS NOT NULL AND rank > 0)
        OR (selection_status = 'NOT_SELECTED' AND (rank IS NULL OR rank > 0))
    ),
    CONSTRAINT candidate_selection_scores CHECK (
        score BETWEEN 0 AND 1 AND temporal_proximity_score BETWEEN 0 AND 1
        AND entity_overlap_score BETWEEN 0 AND 1 AND type_compatibility_score BETWEEN 0 AND 1
        AND shared_entity_count > 0 AND time_distance_seconds >= 0
    ),
    CONSTRAINT candidate_selection_hashes CHECK (
        evaluation_fingerprint ~ '^[0-9a-f]{64}$' AND source_facts_fingerprint ~ '^[0-9a-f]{64}$'
    ),
    CONSTRAINT candidate_selection_versions CHECK (
        source_event_facts_version > 0 AND source_membership_version >= 0 AND source_snapshot_version > 0
    ),
    CONSTRAINT candidate_selection_reasons_array CHECK (jsonb_typeof(reason_codes) = 'array')
);
CREATE UNIQUE INDEX candidate_selection_rank_idx ON candidate_selection_results (run_id, rank) WHERE rank IS NOT NULL;
CREATE INDEX candidate_selection_target_idx ON candidate_selection_results (target_event_id, selection_status, source_event_id);

CREATE TABLE causal_candidates (
    candidate_id UUID PRIMARY KEY,
    source_event_id UUID NOT NULL,
    target_event_id UUID NOT NULL,
    search_version VARCHAR(100) NOT NULL,
    status VARCHAR(16) NOT NULL,
    active_evaluation_fingerprint CHAR(64),
    active_run_id UUID,
    lifecycle_version BIGINT NOT NULL,
    activated_at TIMESTAMPTZ NOT NULL,
    stale_at TIMESTAMPTZ,
    CONSTRAINT causal_candidates_business_key UNIQUE (source_event_id, target_event_id, search_version),
    CONSTRAINT causal_candidates_not_self CHECK (source_event_id <> target_event_id),
    CONSTRAINT causal_candidates_lifecycle_version CHECK (lifecycle_version > 0),
    CONSTRAINT causal_candidates_status CHECK (status IN ('ACTIVE', 'STALE')),
    CONSTRAINT causal_candidates_status_shape CHECK (
        (status = 'ACTIVE' AND active_evaluation_fingerprint IS NOT NULL AND active_run_id IS NOT NULL AND stale_at IS NULL)
        OR (status = 'STALE' AND active_evaluation_fingerprint IS NULL AND active_run_id IS NULL AND stale_at IS NOT NULL)
    )
);
ALTER TABLE causal_candidates ADD CONSTRAINT causal_candidates_active_run_target_fk
    FOREIGN KEY (active_run_id, target_event_id)
    REFERENCES candidate_search_runs(run_id, target_event_id);
CREATE INDEX causal_candidates_target_active_idx ON causal_candidates (target_event_id, source_event_id) WHERE status = 'ACTIVE';

CREATE TABLE candidate_message_inbox (
    message_id UUID PRIMARY KEY,
    event_id UUID NOT NULL,
    event_facts_version BIGINT NOT NULL,
    payload_fingerprint CHAR(64) NOT NULL,
    processed_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT candidate_message_inbox_version CHECK (event_facts_version > 0),
    CONSTRAINT candidate_message_inbox_hash CHECK (payload_fingerprint ~ '^[0-9a-f]{64}$')
);
