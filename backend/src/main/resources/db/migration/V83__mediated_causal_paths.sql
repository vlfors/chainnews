-- REL-130: an observed mechanism path is independent from an accepted end-to-end relation.
-- Nothing in this schema derives or inserts event_relations from path traversal.

CREATE TABLE mediated_causal_path_versions (
    path_id UUID NOT NULL,
    path_version BIGINT NOT NULL,
    -- Match the legacy accepted-relation contract: endpoint UUIDs remain readable even when
    -- an old fixture/database has no canonical events row to reference.
    source_event_id UUID NOT NULL,
    target_event_id UUID NOT NULL,
    mediation VARCHAR(16) NOT NULL,
    status VARCHAR(16) NOT NULL,
    end_to_end_relation_id UUID REFERENCES event_relations(relation_id),
    end_to_end_relation_version BIGINT,
    material_fingerprint CHAR(64) NOT NULL,
    snapshot JSONB NOT NULL,
    recorded_at TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (path_id, path_version),
    CONSTRAINT mediated_causal_path_version_positive CHECK (path_version > 0),
    CONSTRAINT mediated_causal_path_direction CHECK (source_event_id <> target_event_id),
    CONSTRAINT mediated_causal_path_mediation CHECK (mediation IN ('DIRECT', 'MEDIATED', 'UNKNOWN')),
    CONSTRAINT mediated_causal_path_status CHECK (status IN ('ACTIVE', 'REVOKED')),
    CONSTRAINT mediated_causal_path_relation_version_fk FOREIGN KEY
        (end_to_end_relation_id, end_to_end_relation_version)
        REFERENCES event_relation_versions(relation_id, relation_version),
    CONSTRAINT mediated_causal_path_relation_shape CHECK (
        (end_to_end_relation_id IS NULL AND end_to_end_relation_version IS NULL)
        OR (end_to_end_relation_id IS NOT NULL AND end_to_end_relation_version > 0)),
    CONSTRAINT mediated_causal_path_hash CHECK (material_fingerprint ~ '^[0-9a-f]{64}$'),
    CONSTRAINT mediated_causal_path_snapshot_object CHECK (jsonb_typeof(snapshot) = 'object'),
    CONSTRAINT mediated_causal_path_snapshot_header CHECK (
        (snapshot ->> 'pathId')::uuid = path_id
        AND (snapshot ->> 'pathVersion')::bigint = path_version
        AND (snapshot ->> 'sourceEventId')::uuid = source_event_id
        AND (snapshot ->> 'targetEventId')::uuid = target_event_id
        AND snapshot ->> 'mediation' = mediation
        AND snapshot ->> 'status' = status
        AND snapshot ->> 'materialFingerprint' = material_fingerprint)
);

CREATE TABLE mediated_causal_paths (
    path_id UUID PRIMARY KEY,
    path_version BIGINT NOT NULL,
    source_event_id UUID NOT NULL,
    target_event_id UUID NOT NULL,
    mediation VARCHAR(16) NOT NULL,
    status VARCHAR(16) NOT NULL,
    end_to_end_relation_id UUID,
    end_to_end_relation_version BIGINT,
    material_fingerprint CHAR(64) NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL,
    FOREIGN KEY (path_id, path_version)
        REFERENCES mediated_causal_path_versions(path_id, path_version)
);

CREATE INDEX mediated_causal_paths_active_pair_idx
    ON mediated_causal_paths(source_event_id, target_event_id, path_id)
    WHERE status = 'ACTIVE';

CREATE TRIGGER mediated_causal_path_versions_immutable
    BEFORE UPDATE OR DELETE ON mediated_causal_path_versions
    FOR EACH ROW EXECUTE FUNCTION validation_row_immutable();

CREATE OR REPLACE FUNCTION mediated_causal_paths_matches_history() RETURNS trigger AS $$
DECLARE
    version_row mediated_causal_path_versions%ROWTYPE;
BEGIN
    IF TG_OP = 'UPDATE' AND NEW.path_version <= OLD.path_version THEN
        RAISE EXCEPTION 'mediated causal path versions only move forward';
    END IF;
    SELECT * INTO version_row FROM mediated_causal_path_versions
      WHERE path_id = NEW.path_id AND path_version = NEW.path_version;
    IF NOT FOUND
       OR version_row.source_event_id <> NEW.source_event_id
       OR version_row.target_event_id <> NEW.target_event_id
       OR version_row.mediation <> NEW.mediation
       OR version_row.status <> NEW.status
       OR version_row.end_to_end_relation_id IS DISTINCT FROM NEW.end_to_end_relation_id
       OR version_row.end_to_end_relation_version IS DISTINCT FROM NEW.end_to_end_relation_version
       OR version_row.material_fingerprint <> NEW.material_fingerprint THEN
        RAISE EXCEPTION 'mediated causal path current row does not match history';
    END IF;
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER mediated_causal_paths_history_guard
    BEFORE INSERT OR UPDATE ON mediated_causal_paths
    FOR EACH ROW EXECUTE FUNCTION mediated_causal_paths_matches_history();
