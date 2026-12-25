-- Validation / Causal Decision Policy: pre-assessment hypothesis registry, immutable decisions,
-- verification reports, typed evidence references and the accepted relation lifecycle. No
-- foreign keys reference other modules: their UUIDs and fingerprints are contract references.

CREATE FUNCTION validation_row_immutable() RETURNS trigger AS $$
BEGIN
    RAISE EXCEPTION '% rows are immutable', TG_TABLE_NAME;
END;
$$ LANGUAGE plpgsql;

CREATE TABLE causal_validation_inbox (
    message_id UUID PRIMARY KEY,
    message_type VARCHAR(64) NOT NULL,
    outcome VARCHAR(32),
    received_at TIMESTAMPTZ NOT NULL
);

CREATE TABLE relation_hypotheses (
    hypothesis_id UUID PRIMARY KEY,
    source_event_id UUID NOT NULL,
    target_event_id UUID NOT NULL,
    relation_family VARCHAR(32) NOT NULL,
    status VARCHAR(16) NOT NULL,
    revision BIGINT NOT NULL,
    latest_decision_id UUID,
    latest_decision_version BIGINT NOT NULL DEFAULT 0,
    latest_target_generation BIGINT NOT NULL DEFAULT 0,
    created_at TIMESTAMPTZ NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL,

    CONSTRAINT relation_hypotheses_identity_key UNIQUE (source_event_id, target_event_id, relation_family),
    CONSTRAINT relation_hypotheses_direction CHECK (source_event_id <> target_event_id),
    CONSTRAINT relation_hypotheses_family CHECK (relation_family = 'INFLUENCE'),
    CONSTRAINT relation_hypotheses_status CHECK (status IN ('ACTIVE', 'DEFERRED', 'REJECTED', 'ACCEPTED')),
    CONSTRAINT relation_hypotheses_versions CHECK (
        revision > 0 AND latest_decision_version >= 0 AND latest_target_generation >= 0
        AND (latest_decision_id IS NULL) = (latest_decision_version = 0)
    )
);

-- Identity of an existing hypothesis never changes, and hypotheses are never deleted.
CREATE FUNCTION relation_hypotheses_identity_immutable() RETURNS trigger AS $$
BEGIN
    IF TG_OP = 'DELETE' THEN
        RAISE EXCEPTION 'relation hypotheses are never deleted';
    END IF;
    IF NEW.hypothesis_id <> OLD.hypothesis_id OR NEW.source_event_id <> OLD.source_event_id
       OR NEW.target_event_id <> OLD.target_event_id OR NEW.relation_family <> OLD.relation_family
       OR NEW.revision < OLD.revision OR NEW.latest_decision_version < OLD.latest_decision_version THEN
        RAISE EXCEPTION 'relation hypothesis identity is immutable and its versions are monotonic';
    END IF;
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER relation_hypotheses_identity_guard
    BEFORE UPDATE OR DELETE ON relation_hypotheses
    FOR EACH ROW EXECUTE FUNCTION relation_hypotheses_identity_immutable();

CREATE TABLE relation_hypothesis_discoveries (
    hypothesis_id UUID NOT NULL REFERENCES relation_hypotheses (hypothesis_id),
    candidate_id UUID NOT NULL,
    candidate_lifecycle_version BIGINT NOT NULL,
    evaluation_fingerprint CHAR(64) NOT NULL,
    run_id UUID NOT NULL,
    target_generation BIGINT NOT NULL,
    discovery_fingerprint CHAR(64) NOT NULL,
    analysis_id UUID,
    discovered_at TIMESTAMPTZ NOT NULL,

    CONSTRAINT relation_hypothesis_discoveries_pk PRIMARY KEY (
        candidate_id, candidate_lifecycle_version, evaluation_fingerprint, run_id, target_generation
    ),
    CONSTRAINT relation_hypothesis_discoveries_fingerprint_key UNIQUE (discovery_fingerprint),
    CONSTRAINT relation_hypothesis_discoveries_versions CHECK (
        candidate_lifecycle_version > 0 AND target_generation > 0
    ),
    CONSTRAINT relation_hypothesis_discoveries_hash CHECK (
        evaluation_fingerprint ~ '^[0-9a-f]{64}$' AND discovery_fingerprint ~ '^[0-9a-f]{64}$'
    )
);

CREATE INDEX relation_hypothesis_discoveries_hypothesis_idx ON relation_hypothesis_discoveries (hypothesis_id);

-- A discovery only gains the link to its immutable analysis once.
CREATE FUNCTION relation_hypothesis_discoveries_append_only() RETURNS trigger AS $$
BEGIN
    IF TG_OP = 'DELETE' OR OLD.analysis_id IS NOT NULL OR NEW.analysis_id IS NULL
       OR (to_jsonb(NEW) - 'analysis_id') <> (to_jsonb(OLD) - 'analysis_id') THEN
        RAISE EXCEPTION 'hypothesis discoveries are append-only';
    END IF;
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER relation_hypothesis_discoveries_guard
    BEFORE UPDATE OR DELETE ON relation_hypothesis_discoveries
    FOR EACH ROW EXECUTE FUNCTION relation_hypothesis_discoveries_append_only();

CREATE TABLE relation_hypothesis_reconciliations (
    reconciliation_id UUID PRIMARY KEY,
    old_hypothesis_id UUID NOT NULL REFERENCES relation_hypotheses (hypothesis_id),
    new_hypothesis_id UUID NOT NULL REFERENCES relation_hypotheses (hypothesis_id),
    reason VARCHAR(64) NOT NULL,
    upstream_event_version BIGINT NOT NULL,
    reconciled_at TIMESTAMPTZ NOT NULL,

    CONSTRAINT relation_hypothesis_reconciliations_key UNIQUE (old_hypothesis_id, new_hypothesis_id, upstream_event_version),
    CONSTRAINT relation_hypothesis_reconciliations_change CHECK (old_hypothesis_id <> new_hypothesis_id),
    CONSTRAINT relation_hypothesis_reconciliations_version CHECK (upstream_event_version > 0)
);

CREATE TRIGGER relation_hypothesis_reconciliations_immutable
    BEFORE UPDATE OR DELETE ON relation_hypothesis_reconciliations
    FOR EACH ROW EXECUTE FUNCTION validation_row_immutable();

CREATE TABLE causal_decisions (
    decision_id UUID PRIMARY KEY,
    hypothesis_id UUID NOT NULL REFERENCES relation_hypotheses (hypothesis_id),
    decision_version BIGINT NOT NULL,
    analysis_id UUID NOT NULL,
    candidate_id UUID,
    target_generation BIGINT NOT NULL,
    outcome VARCHAR(16) NOT NULL,
    recommended_relation_type VARCHAR(32),
    accepted_relation_type VARCHAR(32),
    authority VARCHAR(16) NOT NULL,
    reason_codes JSONB NOT NULL,
    support_profile JSONB NOT NULL,
    support_score DOUBLE PRECISION NOT NULL,
    verification_policy_version VARCHAR(64) NOT NULL,
    scoring_policy_version VARCHAR(64) NOT NULL,
    decision_policy_version VARCHAR(64) NOT NULL,
    input_fingerprint CHAR(64) NOT NULL,
    decided_at TIMESTAMPTZ NOT NULL,

    CONSTRAINT causal_decisions_semantic_key UNIQUE (
        analysis_id, verification_policy_version, scoring_policy_version, decision_policy_version
    ),
    CONSTRAINT causal_decisions_version_key UNIQUE (hypothesis_id, decision_version),
    CONSTRAINT causal_decisions_versions CHECK (decision_version > 0 AND target_generation > 0),
    CONSTRAINT causal_decisions_outcome CHECK (outcome IN ('ACCEPT', 'REJECT', 'DEFER')),
    CONSTRAINT causal_decisions_types CHECK (
        (recommended_relation_type IS NULL OR recommended_relation_type IN ('CAUSES', 'CONTRIBUTES_TO'))
        AND (accepted_relation_type IS NULL OR accepted_relation_type IN ('CAUSES', 'CONTRIBUTES_TO'))
        AND ((outcome = 'ACCEPT') = (accepted_relation_type IS NOT NULL))
    ),
    CONSTRAINT causal_decisions_authority CHECK (authority IN ('POLICY', 'HUMAN')),
    -- NaN and infinities fall outside the range in PostgreSQL ordering.
    CONSTRAINT causal_decisions_score CHECK (support_score >= 0 AND support_score <= 1),
    CONSTRAINT causal_decisions_hash CHECK (input_fingerprint ~ '^[0-9a-f]{64}$'),
    CONSTRAINT causal_decisions_json CHECK (
        jsonb_typeof(reason_codes) = 'array' AND jsonb_array_length(reason_codes) > 0
        AND jsonb_typeof(support_profile) = 'object'
        AND support_profile ->> 'scoringPolicyVersion' = scoring_policy_version
        AND (support_profile ->> 'supportScore')::double precision = support_score
    )
);

CREATE TRIGGER causal_decisions_immutable
    BEFORE UPDATE OR DELETE ON causal_decisions
    FOR EACH ROW EXECUTE FUNCTION validation_row_immutable();

ALTER TABLE relation_hypotheses
    ADD CONSTRAINT relation_hypotheses_latest_decision_fk
        FOREIGN KEY (latest_decision_id) REFERENCES causal_decisions (decision_id) DEFERRABLE INITIALLY DEFERRED;

CREATE TABLE causal_verification_reports (
    decision_id UUID PRIMARY KEY REFERENCES causal_decisions (decision_id),
    hypothesis_id UUID NOT NULL,
    analysis_id UUID NOT NULL,
    verification_policy_version VARCHAR(64) NOT NULL,
    report JSONB NOT NULL,
    created_at TIMESTAMPTZ NOT NULL,

    CONSTRAINT causal_verification_reports_header CHECK (
        jsonb_typeof(report) = 'object'
        AND (report ->> 'hypothesisId')::uuid = hypothesis_id
        AND (report ->> 'analysisId')::uuid = analysis_id
        AND report ->> 'verificationPolicyVersion' = verification_policy_version
    )
);

CREATE TRIGGER causal_verification_reports_immutable
    BEFORE UPDATE OR DELETE ON causal_verification_reports
    FOR EACH ROW EXECUTE FUNCTION validation_row_immutable();

CREATE TABLE relation_evidence_refs (
    analysis_id UUID NOT NULL,
    verification_policy_version VARCHAR(64) NOT NULL,
    evidence_id TEXT NOT NULL,
    evidence_role VARCHAR(32) NOT NULL,
    position VARCHAR(16) NOT NULL,
    target_kind VARCHAR(16) NOT NULL,
    target_ref TEXT NOT NULL,
    hypothesis_id UUID NOT NULL REFERENCES relation_hypotheses (hypothesis_id),
    decision_id UUID NOT NULL REFERENCES causal_decisions (decision_id),
    event_id UUID,
    article_id UUID,
    mention_id UUID,
    publisher_key VARCHAR(255),
    provenance_fingerprint CHAR(64),
    assertion_mode VARCHAR(16) NOT NULL,
    strength VARCHAR(16) NOT NULL,
    resolution_status VARCHAR(32) NOT NULL,

    CONSTRAINT relation_evidence_refs_pk PRIMARY KEY (
        analysis_id, verification_policy_version, evidence_id, evidence_role, position, target_kind, target_ref
    ),
    CONSTRAINT relation_evidence_refs_role CHECK (evidence_role IN (
        'EXPLICIT_CAUSAL_CLAIM', 'MECHANISM_STATEMENT', 'TEMPORAL_STATEMENT', 'ALTERNATIVE_CAUSE', 'CONTEXT_ONLY'
    )),
    CONSTRAINT relation_evidence_refs_position CHECK (position IN ('SUPPORTS', 'WEAKENS', 'CONTRADICTS', 'CONTEXT_ONLY')),
    CONSTRAINT relation_evidence_refs_target CHECK (target_kind IN ('RELATION', 'MECHANISM_STEP', 'EVENT')),
    CONSTRAINT relation_evidence_refs_mode CHECK (assertion_mode IN ('EXPLICIT', 'IMPLICIT', 'INFERRED')),
    CONSTRAINT relation_evidence_refs_strength CHECK (strength IN ('WEAK', 'MODERATE', 'STRONG')),
    CONSTRAINT relation_evidence_refs_status CHECK (resolution_status IN (
        'RESOLVED_EXACT', 'RESOLVED_BASELINE', 'MISSING', 'FINGERPRINT_MISMATCH', 'TARGET_MISMATCH'
    )),
    CONSTRAINT relation_evidence_refs_resolved CHECK (
        resolution_status NOT IN ('RESOLVED_EXACT', 'RESOLVED_BASELINE')
        OR (article_id IS NOT NULL AND mention_id IS NOT NULL AND provenance_fingerprint = evidence_id)
    )
);

CREATE TRIGGER relation_evidence_refs_immutable
    BEFORE UPDATE OR DELETE ON relation_evidence_refs
    FOR EACH ROW EXECUTE FUNCTION validation_row_immutable();

-- Immutable history; the current state below always points at one of these rows.
CREATE TABLE event_relation_versions (
    relation_id UUID NOT NULL,
    relation_version BIGINT NOT NULL,
    hypothesis_id UUID NOT NULL REFERENCES relation_hypotheses (hypothesis_id),
    source_event_id UUID NOT NULL,
    target_event_id UUID NOT NULL,
    relation_type VARCHAR(32) NOT NULL,
    status VARCHAR(16) NOT NULL,
    decision_id UUID NOT NULL REFERENCES causal_decisions (decision_id),
    decision_version BIGINT NOT NULL,
    analysis_id UUID NOT NULL,
    target_generation BIGINT NOT NULL,
    support_score DOUBLE PRECISION NOT NULL,
    scoring_policy_version VARCHAR(64) NOT NULL,
    decision_policy_version VARCHAR(64) NOT NULL,
    valid_from TIMESTAMPTZ NOT NULL,
    valid_until TIMESTAMPTZ,
    supersedes_version BIGINT,
    change_cause VARCHAR(64) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL,

    CONSTRAINT event_relation_versions_pk PRIMARY KEY (relation_id, relation_version),
    CONSTRAINT event_relation_versions_direction CHECK (source_event_id <> target_event_id),
    CONSTRAINT event_relation_versions_type CHECK (relation_type IN ('CAUSES', 'CONTRIBUTES_TO')),
    -- A version becomes SUPERSEDED only by the existence of a later version.
    CONSTRAINT event_relation_versions_status CHECK (status IN ('ACTIVE', 'REVOKED')),
    CONSTRAINT event_relation_versions_validity CHECK ((status = 'ACTIVE') = (valid_until IS NULL)),
    CONSTRAINT event_relation_versions_score CHECK (support_score >= 0 AND support_score <= 1),
    CONSTRAINT event_relation_versions_chain CHECK (
        relation_version > 0 AND decision_version > 0
        AND ((relation_version = 1) = (supersedes_version IS NULL))
        AND (supersedes_version IS NULL OR supersedes_version = relation_version - 1)
    )
);

CREATE TRIGGER event_relation_versions_immutable
    BEFORE UPDATE OR DELETE ON event_relation_versions
    FOR EACH ROW EXECUTE FUNCTION validation_row_immutable();

CREATE TABLE event_relations (
    relation_id UUID PRIMARY KEY,
    hypothesis_id UUID NOT NULL REFERENCES relation_hypotheses (hypothesis_id),
    source_event_id UUID NOT NULL,
    target_event_id UUID NOT NULL,
    relation_type VARCHAR(32) NOT NULL,
    status VARCHAR(16) NOT NULL,
    relation_version BIGINT NOT NULL,
    decision_id UUID NOT NULL,
    decision_version BIGINT NOT NULL,
    analysis_id UUID NOT NULL,
    target_generation BIGINT NOT NULL,
    support_score DOUBLE PRECISION NOT NULL,
    scoring_policy_version VARCHAR(64) NOT NULL,
    decision_policy_version VARCHAR(64) NOT NULL,
    valid_from TIMESTAMPTZ NOT NULL,
    valid_until TIMESTAMPTZ,
    supersedes_version BIGINT,
    updated_at TIMESTAMPTZ NOT NULL,

    -- One relation row, hence at most one active relation, per hypothesis.
    CONSTRAINT event_relations_hypothesis_key UNIQUE (hypothesis_id),
    CONSTRAINT event_relations_version_fk FOREIGN KEY (relation_id, relation_version)
        REFERENCES event_relation_versions (relation_id, relation_version),
    CONSTRAINT event_relations_type CHECK (relation_type IN ('CAUSES', 'CONTRIBUTES_TO')),
    CONSTRAINT event_relations_status CHECK (status IN ('ACTIVE', 'REVOKED')),
    CONSTRAINT event_relations_score CHECK (support_score >= 0 AND support_score <= 1)
);

CREATE INDEX event_relations_active_idx ON event_relations (relation_id) WHERE status = 'ACTIVE';
CREATE INDEX event_relations_pair_idx ON event_relations (source_event_id, target_event_id) WHERE status = 'ACTIVE';

-- The current row equals its referenced history version and only moves forward.
CREATE FUNCTION event_relations_matches_history() RETURNS trigger AS $$
DECLARE
    version_row event_relation_versions%ROWTYPE;
BEGIN
    IF TG_OP = 'UPDATE' AND NEW.relation_version <= OLD.relation_version THEN
        RAISE EXCEPTION 'event relation versions only move forward';
    END IF;
    SELECT * INTO version_row FROM event_relation_versions
    WHERE relation_id = NEW.relation_id AND relation_version = NEW.relation_version;
    IF version_row.hypothesis_id <> NEW.hypothesis_id OR version_row.status <> NEW.status
       OR version_row.relation_type <> NEW.relation_type OR version_row.decision_id <> NEW.decision_id
       OR version_row.source_event_id <> NEW.source_event_id OR version_row.target_event_id <> NEW.target_event_id THEN
        RAISE EXCEPTION 'current relation differs from its history version';
    END IF;
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER event_relations_history_guard
    BEFORE INSERT OR UPDATE ON event_relations
    FOR EACH ROW EXECUTE FUNCTION event_relations_matches_history();

CREATE TRIGGER event_relations_no_delete
    BEFORE DELETE ON event_relations
    FOR EACH ROW EXECUTE FUNCTION validation_row_immutable();

CREATE TABLE validation_bootstrap_state (
    singleton BOOLEAN PRIMARY KEY DEFAULT TRUE,
    completed_at TIMESTAMPTZ NOT NULL,

    CONSTRAINT validation_bootstrap_state_singleton CHECK (singleton)
);
