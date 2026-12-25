-- REL-122/123: additive source-of-truth ledger for mention/Event endpoints and
-- versioned propositions. Legacy Event-pair tables remain readable during migration.

CREATE TABLE causal_endpoint_snapshots (
    snapshot_fingerprint CHAR(64) PRIMARY KEY,
    material_fingerprint CHAR(64) NOT NULL,
    endpoint_id UUID NOT NULL,
    endpoint_kind VARCHAR(16) NOT NULL,
    event_id UUID,
    snapshot JSONB NOT NULL,
    created_at TIMESTAMPTZ NOT NULL,
    CONSTRAINT causal_endpoint_snapshots_kind CHECK (endpoint_kind IN ('MENTION', 'EVENT')),
    CONSTRAINT causal_endpoint_snapshots_binding CHECK (
        (endpoint_kind = 'MENTION' AND event_id IS NULL)
        OR (endpoint_kind = 'EVENT' AND event_id IS NOT NULL)),
    CONSTRAINT causal_endpoint_snapshots_hash CHECK (
        snapshot_fingerprint ~ '^[0-9a-f]{64}$'
        AND material_fingerprint ~ '^[0-9a-f]{64}$'),
    CONSTRAINT causal_endpoint_snapshots_header CHECK (
        snapshot ->> 'materialFingerprint' = material_fingerprint
        AND (snapshot ->> 'endpointId')::uuid = endpoint_id
        AND snapshot ->> 'kind' = endpoint_kind)
);

CREATE INDEX causal_endpoint_snapshots_material_idx
    ON causal_endpoint_snapshots (material_fingerprint);

CREATE TABLE causal_open_hypothesis_versions (
    hypothesis_id UUID NOT NULL,
    hypothesis_version BIGINT NOT NULL,
    material_fingerprint CHAR(64) NOT NULL,
    source_endpoint_snapshot_fingerprint CHAR(64) NOT NULL
        REFERENCES causal_endpoint_snapshots(snapshot_fingerprint),
    target_endpoint_snapshot_fingerprint CHAR(64) NOT NULL
        REFERENCES causal_endpoint_snapshots(snapshot_fingerprint),
    proposition_fingerprint CHAR(64) NOT NULL,
    initial_origin VARCHAR(64) NOT NULL,
    snapshot JSONB NOT NULL,
    registered_at TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (hypothesis_id, hypothesis_version),
    CONSTRAINT causal_open_hypothesis_version_positive CHECK (hypothesis_version > 0),
    CONSTRAINT causal_open_hypothesis_hashes CHECK (
        material_fingerprint ~ '^[0-9a-f]{64}$'
        AND proposition_fingerprint ~ '^[0-9a-f]{64}$'),
    CONSTRAINT causal_open_hypothesis_header CHECK (
        (snapshot ->> 'hypothesisId')::uuid = hypothesis_id
        AND (snapshot ->> 'hypothesisVersion')::bigint = hypothesis_version
        AND snapshot ->> 'materialFingerprint' = material_fingerprint)
);

CREATE INDEX causal_open_hypothesis_material_idx
    ON causal_open_hypothesis_versions (material_fingerprint);

CREATE TABLE causal_open_hypothesis_current (
    hypothesis_id UUID PRIMARY KEY,
    hypothesis_version BIGINT NOT NULL,
    material_fingerprint CHAR(64) NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL,
    FOREIGN KEY (hypothesis_id, hypothesis_version)
        REFERENCES causal_open_hypothesis_versions(hypothesis_id, hypothesis_version)
);

CREATE TABLE causal_open_hypothesis_channels (
    hypothesis_id UUID NOT NULL,
    channel VARCHAR(64) NOT NULL,
    first_seen_at TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (hypothesis_id, channel)
);

CREATE TABLE causal_open_hypothesis_claims (
    hypothesis_id UUID NOT NULL,
    claim_id UUID NOT NULL,
    first_seen_at TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (hypothesis_id, claim_id)
);

CREATE TABLE causal_open_hypothesis_work (
    hypothesis_id UUID NOT NULL,
    hypothesis_version BIGINT NOT NULL,
    action VARCHAR(16) NOT NULL,
    paid_work_key CHAR(64) NOT NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'READY',
    registered_at TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (hypothesis_id, hypothesis_version, action),
    FOREIGN KEY (hypothesis_id, hypothesis_version)
        REFERENCES causal_open_hypothesis_versions(hypothesis_id, hypothesis_version),
    CONSTRAINT causal_open_hypothesis_work_action CHECK (action IN ('ANALYZE', 'RECONCILE')),
    CONSTRAINT causal_open_hypothesis_work_status CHECK (status IN ('READY', 'CLAIMED', 'COMPLETED', 'FAILED')),
    CONSTRAINT causal_open_hypothesis_work_hash CHECK (paid_work_key ~ '^[0-9a-f]{64}$')
);

-- Only one paid analysis may be scheduled for materially equivalent input, even when it was rediscovered
-- through another channel or was technically promoted from MENTION to EVENT.
CREATE UNIQUE INDEX causal_open_hypothesis_paid_work_idx
    ON causal_open_hypothesis_work (paid_work_key)
    WHERE action = 'ANALYZE';

CREATE TRIGGER causal_endpoint_snapshots_immutable
    BEFORE UPDATE OR DELETE ON causal_endpoint_snapshots
    FOR EACH ROW EXECUTE FUNCTION validation_row_immutable();
CREATE TRIGGER causal_open_hypothesis_versions_immutable
    BEFORE UPDATE OR DELETE ON causal_open_hypothesis_versions
    FOR EACH ROW EXECUTE FUNCTION validation_row_immutable();
CREATE TRIGGER causal_open_hypothesis_channels_immutable
    BEFORE UPDATE OR DELETE ON causal_open_hypothesis_channels
    FOR EACH ROW EXECUTE FUNCTION validation_row_immutable();
CREATE TRIGGER causal_open_hypothesis_claims_immutable
    BEFORE UPDATE OR DELETE ON causal_open_hypothesis_claims
    FOR EACH ROW EXECUTE FUNCTION validation_row_immutable();
