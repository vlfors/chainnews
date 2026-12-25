-- REL-120: an open-label mention may enter bounded shadow discovery without a
-- fabricated EventType. PostgreSQL remains authoritative; unresolved
-- classification is explicit and never means production acceptance.

ALTER TABLE event_mention_normalizations
    DROP CONSTRAINT event_mention_normalizations_version_key,
    DROP CONSTRAINT event_mention_normalizations_values_not_blank;

ALTER TABLE event_mention_normalizations
    ALTER COLUMN event_type DROP NOT NULL,
    ADD COLUMN raw_type_label VARCHAR(128),
    ADD COLUMN classification_state VARCHAR(24),
    ADD COLUMN classification_version BIGINT;

UPDATE event_mention_normalizations normalization
SET raw_type_label = COALESCE(normalization.event_type, mention.raw_type_label),
    classification_state = CASE WHEN normalization.event_type IS NULL THEN 'UNCLASSIFIED' ELSE 'MAPPED' END,
    classification_version = COALESCE((
        SELECT version FROM event_mention_classification_versions classification
        WHERE classification.mention_id = normalization.mention_id AND classification.current
    ), 1)
FROM event_mentions mention
WHERE mention.id = normalization.mention_id;

ALTER TABLE event_mention_normalizations
    ALTER COLUMN raw_type_label SET NOT NULL,
    ALTER COLUMN classification_state SET NOT NULL,
    ALTER COLUMN classification_version SET NOT NULL,
    ADD CONSTRAINT event_mention_normalizations_version_key UNIQUE (
        mention_id, normalization_version, entity_resolution_version, classification_version
    ),
    ADD CONSTRAINT event_mention_normalizations_values_not_blank CHECK (
        btrim(raw_type_label) <> ''
        AND btrim(classification_state) <> ''
        AND (event_type IS NULL OR btrim(event_type) <> '')
        AND btrim(normalized_description) <> ''
        AND btrim(modality) <> ''
        AND (normalized_trigger IS NULL OR btrim(normalized_trigger) <> '')
    ),
    ADD CONSTRAINT event_mention_normalizations_classification_shape CHECK (
        classification_version > 0
        AND ((classification_state = 'MAPPED' AND event_type IS NOT NULL)
          OR (classification_state IN ('UNCLASSIFIED', 'UNMAPPED', 'DISPUTED') AND event_type IS NULL))
    );

ALTER TABLE events
    ALTER COLUMN canonical_type DROP NOT NULL,
    ADD COLUMN raw_type_label VARCHAR(128) NOT NULL DEFAULT 'LEGACY',
    ADD COLUMN classification_state VARCHAR(24) NOT NULL DEFAULT 'MAPPED',
    ADD COLUMN classification_version BIGINT NOT NULL DEFAULT 1,
    ADD CONSTRAINT events_classification_shape CHECK (
        classification_version > 0
        AND btrim(raw_type_label) <> ''
        AND ((classification_state = 'MAPPED' AND canonical_type IS NOT NULL)
          OR (classification_state IN ('UNCLASSIFIED', 'UNMAPPED', 'DISPUTED') AND canonical_type IS NULL))
    );

UPDATE events SET raw_type_label = canonical_type WHERE canonical_type IS NOT NULL;

ALTER TABLE event_constraint_snapshots
    ALTER COLUMN canonical_type DROP NOT NULL,
    ADD COLUMN raw_type_label VARCHAR(128) NOT NULL DEFAULT 'LEGACY',
    ADD COLUMN classification_state VARCHAR(24) NOT NULL DEFAULT 'MAPPED',
    ADD COLUMN classification_version BIGINT NOT NULL DEFAULT 1,
    ADD CONSTRAINT event_constraint_snapshots_classification_shape CHECK (
        classification_version > 0
        AND btrim(raw_type_label) <> ''
        AND ((classification_state = 'MAPPED' AND canonical_type IS NOT NULL)
          OR (classification_state IN ('UNCLASSIFIED', 'UNMAPPED', 'DISPUTED') AND canonical_type IS NULL))
    );

UPDATE event_constraint_snapshots SET raw_type_label = canonical_type WHERE canonical_type IS NOT NULL;

ALTER TABLE candidate_event_facts
    ALTER COLUMN canonical_type DROP NOT NULL,
    ADD COLUMN raw_type_label VARCHAR(128) NOT NULL DEFAULT 'LEGACY',
    ADD COLUMN classification_state VARCHAR(24) NOT NULL DEFAULT 'MAPPED',
    ADD COLUMN classification_version BIGINT NOT NULL DEFAULT 1,
    ADD CONSTRAINT candidate_event_facts_classification_shape CHECK (
        classification_version > 0
        AND btrim(raw_type_label) <> ''
        AND ((classification_state = 'MAPPED' AND canonical_type IS NOT NULL)
          OR (classification_state IN ('UNCLASSIFIED', 'UNMAPPED', 'DISPUTED') AND canonical_type IS NULL))
    );

UPDATE candidate_event_facts SET raw_type_label = canonical_type WHERE canonical_type IS NOT NULL;

CREATE INDEX candidate_event_facts_unknown_shadow_idx
    ON candidate_event_facts (classification_state, time_start, event_id)
    WHERE canonical_type IS NULL;
