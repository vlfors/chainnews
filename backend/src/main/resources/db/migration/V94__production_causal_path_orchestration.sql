-- REL-139: durable, default-off orchestration for bounded multi-step mechanisms.

CREATE TABLE causal_path_jobs (
    job_id UUID PRIMARY KEY,
    run_id UUID NOT NULL,
    source_event_id UUID NOT NULL,
    source_facts_version BIGINT NOT NULL,
    source_membership_version BIGINT NOT NULL,
    target_event_id UUID NOT NULL,
    target_facts_version BIGINT NOT NULL,
    target_membership_version BIGINT NOT NULL,
    material_fingerprint CHAR(64) NOT NULL,
    path_version BIGINT NOT NULL,
    request JSONB NOT NULL,
    status VARCHAR(24) NOT NULL,
    attempt_count INTEGER NOT NULL DEFAULT 0,
    available_at TIMESTAMPTZ NOT NULL,
    claimed_until TIMESTAMPTZ,
    claim_token UUID,
    alternative_count INTEGER NOT NULL DEFAULT 0,
    completed_path_id UUID,
    completed_path_material_fingerprint CHAR(64),
    last_error_code VARCHAR(64),
    correlation_id UUID NOT NULL,
    causation_id UUID NOT NULL,
    created_at TIMESTAMPTZ NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL,
    completed_at TIMESTAMPTZ,
    UNIQUE (source_event_id,target_event_id,material_fingerprint),
    CONSTRAINT causal_path_jobs_direction CHECK (source_event_id <> target_event_id),
    CONSTRAINT causal_path_jobs_versions CHECK (source_facts_version > 0 AND source_membership_version >= 0
        AND target_facts_version > 0 AND target_membership_version >= 0 AND path_version > 0),
    CONSTRAINT causal_path_jobs_hash CHECK (material_fingerprint ~ '^[0-9a-f]{64}$'),
    CONSTRAINT causal_path_jobs_completed_hash CHECK (completed_path_material_fingerprint IS NULL
        OR completed_path_material_fingerprint ~ '^[0-9a-f]{64}$'),
    CONSTRAINT causal_path_jobs_attempts CHECK (attempt_count >= 0 AND alternative_count >= 0),
    CONSTRAINT causal_path_jobs_status CHECK (status IN (
        'READY','PLANNING','REVIEWING','FINALIZING','COMPLETED','NO_PATH','TECHNICAL_BLOCKED')),
    CONSTRAINT causal_path_jobs_claim CHECK (
        (status IN ('PLANNING','FINALIZING') AND claimed_until IS NOT NULL AND claim_token IS NOT NULL)
        OR (status NOT IN ('PLANNING','FINALIZING') AND claimed_until IS NULL AND claim_token IS NULL))
);

CREATE INDEX causal_path_jobs_ready_idx ON causal_path_jobs(status,available_at,created_at);

CREATE TABLE causal_path_alternatives (
    job_id UUID NOT NULL REFERENCES causal_path_jobs(job_id),
    alternative_index INTEGER NOT NULL,
    retrieval_rank INTEGER NOT NULL,
    material_fingerprint CHAR(64) NOT NULL,
    event_ids UUID[] NOT NULL,
    created_at TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (job_id,alternative_index),
    UNIQUE (job_id,material_fingerprint),
    CONSTRAINT causal_path_alternative_bounds CHECK (alternative_index > 0 AND retrieval_rank > 0
        AND cardinality(event_ids) BETWEEN 3 AND 5),
    CONSTRAINT causal_path_alternative_hash CHECK (material_fingerprint ~ '^[0-9a-f]{64}$')
);

CREATE TABLE causal_path_leg_work (
    material_fingerprint CHAR(64) PRIMARY KEY,
    cause_event_id UUID NOT NULL,
    effect_event_id UUID NOT NULL,
    candidate_id UUID NOT NULL,
    status VARCHAR(16) NOT NULL,
    attempt_count INTEGER NOT NULL DEFAULT 0,
    available_at TIMESTAMPTZ NOT NULL,
    claimed_until TIMESTAMPTZ,
    claim_token UUID,
    review_id UUID,
    evidence_level VARCHAR(16),
    evidence_ids TEXT[],
    last_error_code VARCHAR(64),
    created_at TIMESTAMPTZ NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL,
    completed_at TIMESTAMPTZ,
    CONSTRAINT causal_path_leg_direction CHECK (cause_event_id <> effect_event_id),
    CONSTRAINT causal_path_leg_hash CHECK (material_fingerprint ~ '^[0-9a-f]{64}$'),
    CONSTRAINT causal_path_leg_status CHECK (status IN (
        'READY','CLAIMED','ACCEPTED','REJECTED','UNRESOLVED','FAILED')),
    CONSTRAINT causal_path_leg_attempts CHECK (attempt_count >= 0),
    CONSTRAINT causal_path_leg_claim CHECK (
        (status='CLAIMED' AND claimed_until IS NOT NULL AND claim_token IS NOT NULL)
        OR (status<>'CLAIMED' AND claimed_until IS NULL AND claim_token IS NULL)),
    CONSTRAINT causal_path_leg_verdict CHECK (
        (status IN ('ACCEPTED','REJECTED','UNRESOLVED') AND review_id IS NOT NULL
            AND evidence_level IS NOT NULL AND cardinality(evidence_ids) > 0)
        OR (status NOT IN ('ACCEPTED','REJECTED','UNRESOLVED') AND review_id IS NULL
            AND evidence_level IS NULL AND evidence_ids IS NULL))
);

CREATE INDEX causal_path_leg_work_ready_idx ON causal_path_leg_work(status,available_at,created_at);

CREATE TABLE causal_path_alternative_legs (
    job_id UUID NOT NULL,
    alternative_index INTEGER NOT NULL,
    position INTEGER NOT NULL,
    leg_material_fingerprint CHAR(64) NOT NULL REFERENCES causal_path_leg_work(material_fingerprint),
    PRIMARY KEY (job_id,alternative_index,position),
    UNIQUE (job_id,alternative_index,leg_material_fingerprint),
    FOREIGN KEY (job_id,alternative_index)
        REFERENCES causal_path_alternatives(job_id,alternative_index),
    CONSTRAINT causal_path_alternative_leg_position CHECK (position BETWEEN 1 AND 4)
);

CREATE INDEX causal_path_alternative_legs_work_idx
    ON causal_path_alternative_legs(leg_material_fingerprint,job_id,alternative_index);
