-- Canonical events and versioned mention assignments are derived data.
-- Raw event_mentions remain immutable observations.

CREATE TABLE events (
    id UUID PRIMARY KEY,
    canonical_type VARCHAR(64) NOT NULL,
    canonical_constraints JSONB NOT NULL,
    membership_version BIGINT NOT NULL DEFAULT 0,
    consistency_status VARCHAR(32) NOT NULL DEFAULT 'CONSISTENT',
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,

    CONSTRAINT events_type_not_blank
        CHECK (btrim(canonical_type) <> ''),
    CONSTRAINT events_constraints_object
        CHECK (jsonb_typeof(canonical_constraints) = 'object'),
    CONSTRAINT events_membership_version_non_negative
        CHECK (membership_version >= 0),
    CONSTRAINT events_consistency_status_check
        CHECK (consistency_status IN ('CONSISTENT', 'INCONSISTENT'))
);

CREATE INDEX events_type_created_idx
    ON events (canonical_type, created_at DESC);

CREATE TABLE event_mention_assignments (
    id UUID PRIMARY KEY,
    mention_id UUID NOT NULL,
    event_id UUID NOT NULL,
    assignment_version BIGINT NOT NULL,
    resolution_policy_version VARCHAR(100) NOT NULL,
    active BOOLEAN NOT NULL DEFAULT TRUE,
    superseded_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,

    CONSTRAINT event_mention_assignments_mention_fk
        FOREIGN KEY (mention_id)
        REFERENCES event_mentions (id),
    CONSTRAINT event_mention_assignments_event_fk
        FOREIGN KEY (event_id)
        REFERENCES events (id),
    CONSTRAINT event_mention_assignments_version_non_negative
        CHECK (assignment_version >= 0),
    CONSTRAINT event_mention_assignments_policy_not_blank
        CHECK (btrim(resolution_policy_version) <> ''),
    CONSTRAINT event_mention_assignments_lifecycle_check
        CHECK (
            (active AND superseded_at IS NULL)
            OR (NOT active AND superseded_at IS NOT NULL)
        ),
    CONSTRAINT event_mention_assignments_version_key
        UNIQUE (mention_id, assignment_version)
);

CREATE UNIQUE INDEX event_mention_assignments_one_active_idx
    ON event_mention_assignments (mention_id)
    WHERE active;

CREATE INDEX event_mention_assignments_event_active_idx
    ON event_mention_assignments (event_id, mention_id)
    WHERE active;
