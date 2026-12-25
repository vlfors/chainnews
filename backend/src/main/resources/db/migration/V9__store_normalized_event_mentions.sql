-- Immutable, reproducible normalization snapshots. Raw event_mentions remain
-- unchanged and can be reprocessed with a newer normalization version.

CREATE TABLE event_mention_normalizations (
    id UUID PRIMARY KEY,
    mention_id UUID NOT NULL,
    normalization_version VARCHAR(100) NOT NULL,
    entity_resolution_version VARCHAR(100) NOT NULL,
    normalization_hash VARCHAR(64) NOT NULL,
    event_type VARCHAR(64) NOT NULL,
    normalized_description TEXT NOT NULL,
    modality VARCHAR(32) NOT NULL,
    normalized_trigger TEXT,
    normalized_participants JSONB NOT NULL,
    normalized_locations JSONB NOT NULL,
    normalized_time JSONB NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,

    CONSTRAINT event_mention_normalizations_mention_fk
        FOREIGN KEY (mention_id)
        REFERENCES event_mentions (id),
    CONSTRAINT event_mention_normalizations_version_key
        UNIQUE (
            mention_id,
            normalization_version,
            entity_resolution_version
        ),
    CONSTRAINT event_mention_normalizations_versions_not_blank
        CHECK (
            btrim(normalization_version) <> ''
            AND btrim(entity_resolution_version) <> ''
        ),
    CONSTRAINT event_mention_normalizations_hash_check
        CHECK (normalization_hash ~ '^[0-9a-f]{64}$'),
    CONSTRAINT event_mention_normalizations_values_not_blank
        CHECK (
            btrim(event_type) <> ''
            AND btrim(normalized_description) <> ''
            AND btrim(modality) <> ''
            AND (
                normalized_trigger IS NULL
                OR btrim(normalized_trigger) <> ''
            )
        ),
    CONSTRAINT event_mention_normalizations_participants_array
        CHECK (jsonb_typeof(normalized_participants) = 'array'),
    CONSTRAINT event_mention_normalizations_locations_array
        CHECK (jsonb_typeof(normalized_locations) = 'array'),
    CONSTRAINT event_mention_normalizations_time_object
        CHECK (jsonb_typeof(normalized_time) = 'object')
);

CREATE INDEX event_mention_normalizations_mention_created_idx
    ON event_mention_normalizations (mention_id, created_at DESC);
