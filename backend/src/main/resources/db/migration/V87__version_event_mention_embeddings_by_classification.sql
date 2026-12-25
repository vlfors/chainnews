-- A classification change changes the mention representation. Keep old vectors
-- for replay, but fence candidate retrieval to the current classification.

ALTER TABLE event_mention_embeddings
    DROP CONSTRAINT event_mention_embeddings_reproducible_key,
    ADD COLUMN classification_version BIGINT NOT NULL DEFAULT 1,
    ADD CONSTRAINT event_mention_embeddings_classification_version_positive
        CHECK (classification_version > 0),
    ADD CONSTRAINT event_mention_embeddings_reproducible_key UNIQUE (
        mention_id,
        classification_version,
        representation_version,
        representation_hash,
        provider,
        model,
        model_version
    );

CREATE INDEX event_mention_embeddings_current_classification_idx
    ON event_mention_embeddings (
        mention_id,
        classification_version,
        provider,
        model,
        model_version,
        representation_version
    );
