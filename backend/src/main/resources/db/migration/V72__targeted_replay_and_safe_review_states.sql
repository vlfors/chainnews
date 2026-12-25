-- REL-105/113/114: one material-generation fence and independent semantic, scheduling and publication state.

ALTER TABLE relation_hypothesis_discoveries
    ADD COLUMN material_fingerprint CHAR(64) NOT NULL DEFAULT repeat('0', 64),
    ADD CONSTRAINT relation_hypothesis_discoveries_material_hash
        CHECK (material_fingerprint ~ '^[0-9a-f]{64}$');
ALTER TABLE relation_hypothesis_discoveries ALTER COLUMN material_fingerprint DROP DEFAULT;

ALTER TABLE relation_hypotheses
    ADD COLUMN latest_material_generation BIGINT NOT NULL DEFAULT 0,
    ADD COLUMN latest_material_fingerprint CHAR(64),
    ADD CONSTRAINT relation_hypotheses_material_generation CHECK (latest_material_generation >= 0),
    ADD CONSTRAINT relation_hypotheses_material_shape CHECK (
        (latest_material_generation = 0 AND latest_material_fingerprint IS NULL)
        OR (latest_material_generation > 0 AND latest_material_fingerprint ~ '^[0-9a-f]{64}$')
    );

CREATE TABLE causal_semantic_states (
    decision_id UUID PRIMARY KEY REFERENCES causal_decisions (decision_id),
    hypothesis_id UUID NOT NULL REFERENCES relation_hypotheses (hypothesis_id),
    state VARCHAR(24) NOT NULL,
    reason_codes JSONB NOT NULL,
    material_generation BIGINT NOT NULL,
    recorded_at TIMESTAMPTZ NOT NULL,
    CONSTRAINT causal_semantic_states_state CHECK (
        state IN ('PENDING', 'ACCEPTED', 'REJECTED', 'UNRESOLVED', 'TECHNICAL_BLOCKED')
    ),
    CONSTRAINT causal_semantic_states_reasons CHECK (jsonb_typeof(reason_codes) = 'array'),
    CONSTRAINT causal_semantic_states_generation CHECK (material_generation >= 0)
);

CREATE TRIGGER causal_semantic_states_immutable
    BEFORE UPDATE OR DELETE ON causal_semantic_states
    FOR EACH ROW EXECUTE FUNCTION validation_row_immutable();

ALTER TABLE causal_model_review_applications DROP CONSTRAINT causal_model_review_applications_outcome;
ALTER TABLE causal_model_review_applications
    ADD COLUMN semantic_state VARCHAR(24),
    ADD COLUMN scheduling_state VARCHAR(24),
    ADD COLUMN reason_code VARCHAR(64),
    ADD CONSTRAINT causal_model_review_applications_outcome
        CHECK (outcome IN ('APPLIED', 'STALE', 'OPERATIONAL')),
    ADD CONSTRAINT causal_model_review_applications_operational_shape CHECK (
        (outcome <> 'OPERATIONAL' AND semantic_state IS NULL AND scheduling_state IS NULL)
        OR (outcome = 'OPERATIONAL'
            AND semantic_state IN ('PENDING', 'TECHNICAL_BLOCKED')
            AND scheduling_state IN ('FAILED', 'BUDGET_BLOCKED', 'SUPERSEDED')
            AND reason_code IS NOT NULL AND btrim(reason_code) <> '')
    );

CREATE TABLE relation_publication_state_versions (
    hypothesis_id UUID NOT NULL REFERENCES relation_hypotheses (hypothesis_id),
    state_version BIGINT NOT NULL,
    state VARCHAR(16) NOT NULL,
    decision_id UUID REFERENCES causal_decisions (decision_id),
    relation_version BIGINT,
    material_generation BIGINT NOT NULL,
    reason_code VARCHAR(64) NOT NULL,
    recorded_at TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (hypothesis_id, state_version),
    CONSTRAINT relation_publication_state_kind CHECK (state IN ('SHADOW', 'ELIGIBLE', 'ACTIVE', 'REVOKED')),
    CONSTRAINT relation_publication_state_version CHECK (state_version > 0),
    CONSTRAINT relation_publication_state_generation CHECK (material_generation >= 0),
    CONSTRAINT relation_publication_state_reason CHECK (btrim(reason_code) <> '')
);

CREATE TABLE relation_publication_state_current (
    hypothesis_id UUID PRIMARY KEY REFERENCES relation_hypotheses (hypothesis_id),
    state_version BIGINT NOT NULL,
    state VARCHAR(16) NOT NULL,
    decision_id UUID REFERENCES causal_decisions (decision_id),
    relation_version BIGINT,
    material_generation BIGINT NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL,
    CONSTRAINT relation_publication_current_kind CHECK (state IN ('SHADOW', 'ELIGIBLE', 'ACTIVE', 'REVOKED')),
    CONSTRAINT relation_publication_current_version CHECK (state_version > 0),
    CONSTRAINT relation_publication_current_generation CHECK (material_generation >= 0)
);

CREATE TRIGGER relation_publication_state_versions_immutable
    BEFORE UPDATE OR DELETE ON relation_publication_state_versions
    FOR EACH ROW EXECUTE FUNCTION validation_row_immutable();

ALTER TABLE causal_model_review_work DROP CONSTRAINT causal_model_review_work_status;
ALTER TABLE causal_model_review_work ADD CONSTRAINT causal_model_review_work_status CHECK (
    status IN ('PENDING', 'CLAIMED', 'COMPLETED', 'FAILED', 'REDRIVEN', 'BUDGET_BLOCKED', 'SUPERSEDED')
);
ALTER TABLE causal_model_review_work DROP CONSTRAINT causal_model_review_work_completed;
ALTER TABLE causal_model_review_work ADD CONSTRAINT causal_model_review_work_completed CHECK (
    (status IN ('COMPLETED', 'REDRIVEN', 'SUPERSEDED')) = (completed_at IS NOT NULL)
);

CREATE INDEX causal_model_review_work_budget_idx
    ON causal_model_review_work (updated_at, request_id) WHERE status = 'BUDGET_BLOCKED';

ALTER TABLE causal_model_review_requests
    ADD COLUMN admission_outcome VARCHAR(24) NOT NULL DEFAULT 'LEGACY',
    ADD COLUMN admission_priority INTEGER NOT NULL DEFAULT 0,
    ADD COLUMN admission_policy_version VARCHAR(100) NOT NULL DEFAULT 'legacy',
    ADD COLUMN recall_audit BOOLEAN NOT NULL DEFAULT FALSE,
    ADD CONSTRAINT causal_model_review_admission_outcome CHECK (
        admission_outcome IN ('LEGACY', 'PRIMARY', 'RECALL_AUDIT', 'DEFER')
    ),
    ADD CONSTRAINT causal_model_review_admission_priority CHECK (admission_priority >= 0);

CREATE TABLE causal_model_review_scheduling_transitions (
    request_id UUID NOT NULL REFERENCES causal_model_review_requests (request_id),
    transition_version BIGINT NOT NULL,
    state VARCHAR(24) NOT NULL,
    reason_code VARCHAR(64) NOT NULL,
    transitioned_at TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (request_id, transition_version),
    CONSTRAINT causal_review_scheduling_state CHECK (
        state IN ('NEW', 'READY', 'CLAIMED', 'COMPLETED', 'RETRY', 'FAILED', 'BUDGET_BLOCKED', 'SUPERSEDED')
    ),
    CONSTRAINT causal_review_scheduling_version CHECK (transition_version > 0),
    CONSTRAINT causal_review_scheduling_reason CHECK (btrim(reason_code) <> '')
);

CREATE TABLE causal_model_review_scheduling_current (
    request_id UUID PRIMARY KEY REFERENCES causal_model_review_requests (request_id),
    transition_version BIGINT NOT NULL,
    state VARCHAR(24) NOT NULL,
    reason_code VARCHAR(64) NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL,
    CONSTRAINT causal_review_scheduling_current_state CHECK (
        state IN ('NEW', 'READY', 'CLAIMED', 'COMPLETED', 'RETRY', 'FAILED', 'BUDGET_BLOCKED', 'SUPERSEDED')
    ),
    CONSTRAINT causal_review_scheduling_current_version CHECK (transition_version > 0)
);

INSERT INTO causal_model_review_scheduling_transitions (
    request_id, transition_version, state, reason_code, transitioned_at
)
SELECT request_id, 1,
       CASE status
           WHEN 'PENDING' THEN 'READY'
           WHEN 'CLAIMED' THEN 'CLAIMED'
           WHEN 'FAILED' THEN 'FAILED'
           WHEN 'REDRIVEN' THEN 'COMPLETED'
           ELSE 'COMPLETED'
       END,
       'MIGRATION_BACKFILL', updated_at
FROM causal_model_review_work;

INSERT INTO causal_model_review_scheduling_current (
    request_id, transition_version, state, reason_code, updated_at
)
SELECT request_id, transition_version, state, reason_code, transitioned_at
FROM causal_model_review_scheduling_transitions;

CREATE TRIGGER causal_model_review_scheduling_transitions_immutable
    BEFORE UPDATE OR DELETE ON causal_model_review_scheduling_transitions
    FOR EACH ROW EXECUTE FUNCTION validation_row_immutable();

CREATE FUNCTION causal_model_review_scheduling_enqueue_v3() RETURNS trigger AS $$
BEGIN
    INSERT INTO causal_model_review_scheduling_transitions (
        request_id, transition_version, state, reason_code, transitioned_at
    ) VALUES
        (NEW.request_id, 1, 'NEW', 'REQUEST_REGISTERED', NEW.updated_at),
        (NEW.request_id, 2, 'READY', 'WORK_ENQUEUED', NEW.updated_at);
    INSERT INTO causal_model_review_scheduling_current (
        request_id, transition_version, state, reason_code, updated_at
    ) VALUES (NEW.request_id, 2, 'READY', 'WORK_ENQUEUED', NEW.updated_at);
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER causal_model_review_scheduling_enqueue_v3
    AFTER INSERT ON causal_model_review_work
    FOR EACH ROW EXECUTE FUNCTION causal_model_review_scheduling_enqueue_v3();
