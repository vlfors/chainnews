-- Progression audit distinguishes intentionally retained mentions from
-- mentions that were never processed by the current progression policy.

CREATE TABLE event_mention_progression_decisions (
    id UUID PRIMARY KEY,
    mention_id UUID NOT NULL,
    policy_version VARCHAR(100) NOT NULL,
    disposition VARCHAR(16) NOT NULL,
    reason VARCHAR(255) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,

    CONSTRAINT event_mention_progression_decisions_mention_fk
        FOREIGN KEY (mention_id)
        REFERENCES event_mentions (id),
    CONSTRAINT event_mention_progression_decisions_version_key
        UNIQUE (mention_id, policy_version),
    CONSTRAINT event_mention_progression_decisions_version_not_blank
        CHECK (btrim(policy_version) <> ''),
    CONSTRAINT event_mention_progression_decisions_disposition_check
        CHECK (disposition IN ('RESOLVE', 'RETAIN_ONLY')),
    CONSTRAINT event_mention_progression_decisions_reason_not_blank
        CHECK (btrim(reason) <> '')
);

CREATE INDEX event_mention_progression_decisions_version_idx
    ON event_mention_progression_decisions (policy_version, disposition);

-- Event lifecycle is the most advanced modality ever assigned to the Event.
-- Detached assignments still count because the lifecycle never moves back.

ALTER TABLE events
    ADD COLUMN lifecycle_status VARCHAR(16);

UPDATE events event
SET lifecycle_status = source.lifecycle_status
FROM (
    SELECT assignment.event_id,
           CASE MAX(
               CASE mention.modality
                   WHEN 'PLANNED' THEN 1
                   WHEN 'ONGOING' THEN 2
                   WHEN 'OCCURRED' THEN 3
               END
           )
               WHEN 1 THEN 'PLANNED'
               WHEN 2 THEN 'ONGOING'
               WHEN 3 THEN 'OCCURRED'
           END AS lifecycle_status
    FROM event_mention_assignments assignment
    JOIN event_mentions mention
      ON mention.id = assignment.mention_id
    GROUP BY assignment.event_id
) source
WHERE source.event_id = event.id;

DO $$
DECLARE
    unresolved_count BIGINT;
    unresolved_ids TEXT;
BEGIN
    SELECT COUNT(*), string_agg(id::text, ', ' ORDER BY id)
    INTO unresolved_count, unresolved_ids
    FROM events
    WHERE lifecycle_status IS NULL;
    IF unresolved_count > 0 THEN
        RAISE EXCEPTION
            'Cannot derive lifecycle_status for % Event(s) without an assigned PLANNED/ONGOING/OCCURRED mention: %',
            unresolved_count,
            unresolved_ids;
    END IF;
END
$$;

ALTER TABLE events
    ALTER COLUMN lifecycle_status SET NOT NULL;

ALTER TABLE events
    ADD CONSTRAINT events_lifecycle_status_check
        CHECK (lifecycle_status IN ('PLANNED', 'ONGOING', 'OCCURRED'));

CREATE INDEX events_lifecycle_status_idx
    ON events (lifecycle_status, canonical_type, created_at DESC);

-- Historical snapshots keep NULL: they were committed before lifecycle existed.

ALTER TABLE event_constraint_snapshots
    ADD COLUMN lifecycle_status VARCHAR(16);

ALTER TABLE event_constraint_snapshots
    ADD CONSTRAINT event_constraint_snapshots_lifecycle_check
        CHECK (
            lifecycle_status IS NULL
            OR lifecycle_status IN ('PLANNED', 'ONGOING', 'OCCURRED')
        );
