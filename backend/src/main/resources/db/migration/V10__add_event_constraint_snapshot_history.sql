-- Append-only history of every canonical constraint state committed by
-- Event resolution. The events row remains the current-state projection.

CREATE TABLE event_constraint_snapshots (
    event_id UUID NOT NULL,
    snapshot_version BIGINT NOT NULL,
    membership_version BIGINT NOT NULL,
    canonical_type VARCHAR(64) NOT NULL,
    canonical_constraints JSONB NOT NULL,
    consistency_status VARCHAR(32) NOT NULL,
    resolution_decision_id UUID,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,

    CONSTRAINT event_constraint_snapshots_pk
        PRIMARY KEY (event_id, snapshot_version),
    CONSTRAINT event_constraint_snapshots_event_fk
        FOREIGN KEY (event_id)
        REFERENCES events (id),
    CONSTRAINT event_constraint_snapshots_decision_fk
        FOREIGN KEY (resolution_decision_id)
        REFERENCES event_resolution_decisions (id),
    CONSTRAINT event_constraint_snapshots_decision_key
        UNIQUE (resolution_decision_id),
    CONSTRAINT event_constraint_snapshots_versions_positive
        CHECK (snapshot_version > 0 AND membership_version >= 0),
    CONSTRAINT event_constraint_snapshots_type_not_blank
        CHECK (btrim(canonical_type) <> ''),
    CONSTRAINT event_constraint_snapshots_constraints_object
        CHECK (jsonb_typeof(canonical_constraints) = 'object'),
    CONSTRAINT event_constraint_snapshots_consistency_check
        CHECK (consistency_status IN ('CONSISTENT', 'INCONSISTENT'))
);

CREATE INDEX event_constraint_snapshots_event_created_idx
    ON event_constraint_snapshots (event_id, created_at DESC);

-- Preserve the current state of Events created before snapshot history was
-- introduced. A null decision explicitly marks this migration baseline.
INSERT INTO event_constraint_snapshots (
    event_id,
    snapshot_version,
    membership_version,
    canonical_type,
    canonical_constraints,
    consistency_status,
    resolution_decision_id,
    created_at
)
SELECT id,
       1,
       membership_version,
       canonical_type,
       canonical_constraints,
       consistency_status,
       NULL,
       updated_at
FROM events;
