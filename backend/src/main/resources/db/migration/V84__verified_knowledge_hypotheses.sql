-- REL-129: model-suggested knowledge stays outside source evidence and canonical Event identity.

CREATE TABLE knowledge_hypothesis_versions (
    hypothesis_id UUID NOT NULL,
    hypothesis_version BIGINT NOT NULL,
    subject_kind VARCHAR(16) NOT NULL,
    subject_id UUID NOT NULL,
    relation_type VARCHAR(32) NOT NULL,
    status VARCHAR(16) NOT NULL,
    material_fingerprint CHAR(64) NOT NULL,
    snapshot JSONB NOT NULL,
    recorded_at TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (hypothesis_id, hypothesis_version),
    CONSTRAINT knowledge_hypothesis_version_positive CHECK (hypothesis_version > 0),
    CONSTRAINT knowledge_hypothesis_subject_kind CHECK (subject_kind IN ('MENTION', 'ENTITY')),
    CONSTRAINT knowledge_hypothesis_relation_type CHECK (
        relation_type IN ('LOCATED_IN', 'NEAR', 'OPERATED_BY', 'OWNED_BY', 'SERVES_REGION')),
    CONSTRAINT knowledge_hypothesis_status CHECK (
        status IN ('PROPOSED', 'QUEUED', 'VERIFIED', 'REFUTED', 'AMBIGUOUS', 'NOT_FOUND')),
    CONSTRAINT knowledge_hypothesis_hash CHECK (material_fingerprint ~ '^[0-9a-f]{64}$'),
    CONSTRAINT knowledge_hypothesis_snapshot_object CHECK (jsonb_typeof(snapshot) = 'object'),
    CONSTRAINT knowledge_hypothesis_snapshot_header CHECK (
        (snapshot ->> 'hypothesisId')::uuid = hypothesis_id
        AND (snapshot ->> 'version')::bigint = hypothesis_version
        AND snapshot ->> 'subjectKind' = subject_kind
        AND (snapshot ->> 'subjectId')::uuid = subject_id
        AND snapshot ->> 'relationType' = relation_type
        AND snapshot ->> 'status' = status
        AND snapshot ->> 'materialFingerprint' = material_fingerprint)
);

CREATE TABLE knowledge_hypotheses (
    hypothesis_id UUID PRIMARY KEY,
    hypothesis_version BIGINT NOT NULL,
    subject_kind VARCHAR(16) NOT NULL,
    subject_id UUID NOT NULL,
    relation_type VARCHAR(32) NOT NULL,
    status VARCHAR(16) NOT NULL,
    material_fingerprint CHAR(64) NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL,
    FOREIGN KEY (hypothesis_id, hypothesis_version)
        REFERENCES knowledge_hypothesis_versions(hypothesis_id, hypothesis_version)
);

CREATE INDEX knowledge_hypotheses_verified_subject_idx
    ON knowledge_hypotheses(subject_kind, subject_id, relation_type, hypothesis_id)
    WHERE status = 'VERIFIED';

-- Scheduling/retry is deliberately outside the semantic verification history.
CREATE TABLE knowledge_hypothesis_work (
    hypothesis_id UUID PRIMARY KEY REFERENCES knowledge_hypotheses(hypothesis_id),
    hypothesis_version BIGINT NOT NULL,
    attempt_count INTEGER NOT NULL DEFAULT 0,
    available_at TIMESTAMPTZ NOT NULL,
    lock_token UUID,
    locked_until TIMESTAMPTZ,
    last_error_code VARCHAR(200),
    CONSTRAINT knowledge_hypothesis_work_attempt CHECK (attempt_count >= 0),
    CONSTRAINT knowledge_hypothesis_work_lock CHECK (
        (lock_token IS NULL AND locked_until IS NULL)
        OR (lock_token IS NOT NULL AND locked_until IS NOT NULL))
);

CREATE INDEX knowledge_hypothesis_work_claim_idx
    ON knowledge_hypothesis_work(available_at, hypothesis_id);

CREATE TRIGGER knowledge_hypothesis_versions_immutable
    BEFORE UPDATE OR DELETE ON knowledge_hypothesis_versions
    FOR EACH ROW EXECUTE FUNCTION validation_row_immutable();

CREATE OR REPLACE FUNCTION knowledge_hypotheses_matches_history() RETURNS trigger AS $$
DECLARE
    version_row knowledge_hypothesis_versions%ROWTYPE;
BEGIN
    IF TG_OP = 'UPDATE' AND NEW.hypothesis_version <= OLD.hypothesis_version THEN
        RAISE EXCEPTION 'knowledge hypothesis versions only move forward';
    END IF;
    SELECT * INTO version_row FROM knowledge_hypothesis_versions
      WHERE hypothesis_id = NEW.hypothesis_id AND hypothesis_version = NEW.hypothesis_version;
    IF NOT FOUND
       OR version_row.subject_kind <> NEW.subject_kind
       OR version_row.subject_id <> NEW.subject_id
       OR version_row.relation_type <> NEW.relation_type
       OR version_row.status <> NEW.status
       OR version_row.material_fingerprint <> NEW.material_fingerprint THEN
        RAISE EXCEPTION 'knowledge hypothesis current row does not match history';
    END IF;
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER knowledge_hypotheses_history_guard
    BEFORE INSERT OR UPDATE ON knowledge_hypotheses
    FOR EACH ROW EXECUTE FUNCTION knowledge_hypotheses_matches_history();
