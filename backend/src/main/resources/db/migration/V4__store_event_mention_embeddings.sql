-- Versioned derived data. Raw event_mentions remain unchanged and can be
-- embedded again when the representation contract or model version changes.

CREATE TABLE event_mention_embeddings (
    id UUID PRIMARY KEY,
    mention_id UUID NOT NULL,
    representation_version VARCHAR(100) NOT NULL,
    representation_hash VARCHAR(64) NOT NULL,
    representation TEXT NOT NULL,
    provider VARCHAR(64) NOT NULL,
    model VARCHAR(255) NOT NULL,
    model_version VARCHAR(255) NOT NULL,
    dimensions INTEGER NOT NULL,
    embedding REAL[] NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,

    CONSTRAINT event_mention_embeddings_mention_fk
        FOREIGN KEY (mention_id)
        REFERENCES event_mentions (id),
    CONSTRAINT event_mention_embeddings_version_not_blank
        CHECK (btrim(representation_version) <> ''),
    CONSTRAINT event_mention_embeddings_hash_check
        CHECK (representation_hash ~ '^[0-9a-f]{64}$'),
    CONSTRAINT event_mention_embeddings_representation_not_blank
        CHECK (btrim(representation) <> ''),
    CONSTRAINT event_mention_embeddings_model_not_blank
        CHECK (
            btrim(provider) <> ''
            AND btrim(model) <> ''
            AND btrim(model_version) <> ''
        ),
    CONSTRAINT event_mention_embeddings_dimensions_positive
        CHECK (dimensions > 0),
    CONSTRAINT event_mention_embeddings_vector_shape
        CHECK (
            array_ndims(embedding) = 1
            AND cardinality(embedding) = dimensions
            AND array_position(embedding, 'NaN'::REAL) IS NULL
            AND array_position(embedding, 'Infinity'::REAL) IS NULL
            AND array_position(embedding, '-Infinity'::REAL) IS NULL
        ),
    CONSTRAINT event_mention_embeddings_reproducible_key
        UNIQUE (
            mention_id,
            representation_version,
            representation_hash,
            provider,
            model,
            model_version
        )
);

CREATE INDEX event_mention_embeddings_mention_created_idx
    ON event_mention_embeddings (mention_id, created_at DESC);
