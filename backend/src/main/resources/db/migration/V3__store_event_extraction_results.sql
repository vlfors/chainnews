-- Persist only event extraction results that crossed the schema and domain
-- trust boundary. Raw model responses remain diagnostic artifacts and are not
-- treated as accepted domain data.

CREATE TABLE event_extraction_runs (
    id UUID PRIMARY KEY,
    article_id UUID NOT NULL,
    content_hash VARCHAR(64) NOT NULL,
    segmenter_version VARCHAR(100) NOT NULL,
    extractor_version VARCHAR(100) NOT NULL,
    prompt_version VARCHAR(100) NOT NULL,
    schema_version VARCHAR(100) NOT NULL,
    model VARCHAR(255) NOT NULL,
    mention_count INTEGER NOT NULL,
    result JSONB NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,

    CONSTRAINT event_extraction_runs_article_fk
        FOREIGN KEY (article_id)
        REFERENCES articles (id),
    CONSTRAINT event_extraction_runs_content_hash_check
        CHECK (content_hash ~ '^[0-9a-f]{64}$'),
    CONSTRAINT event_extraction_runs_versions_not_blank
        CHECK (
            btrim(segmenter_version) <> ''
            AND btrim(extractor_version) <> ''
            AND btrim(prompt_version) <> ''
            AND btrim(schema_version) <> ''
            AND btrim(model) <> ''
        ),
    CONSTRAINT event_extraction_runs_mention_count_non_negative
        CHECK (mention_count >= 0),
    CONSTRAINT event_extraction_runs_result_object
        CHECK (jsonb_typeof(result) = 'object'),
    CONSTRAINT event_extraction_runs_reproducible_key
        UNIQUE (
            article_id,
            content_hash,
            segmenter_version,
            extractor_version,
            prompt_version,
            schema_version,
            model
        )
);

CREATE INDEX event_extraction_runs_article_created_idx
    ON event_extraction_runs (article_id, created_at DESC);

CREATE TABLE event_mentions (
    id UUID PRIMARY KEY,
    extraction_run_id UUID NOT NULL,
    mention_index INTEGER NOT NULL,
    event_type VARCHAR(64) NOT NULL,
    statement TEXT NOT NULL,
    modality VARCHAR(32) NOT NULL,
    trigger JSONB,
    arguments JSONB NOT NULL,
    event_time JSONB NOT NULL,
    evidence JSONB NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,

    CONSTRAINT event_mentions_extraction_run_fk
        FOREIGN KEY (extraction_run_id)
        REFERENCES event_extraction_runs (id)
        ON DELETE CASCADE,
    CONSTRAINT event_mentions_run_index_key
        UNIQUE (extraction_run_id, mention_index),
    CONSTRAINT event_mentions_index_non_negative
        CHECK (mention_index >= 0),
    CONSTRAINT event_mentions_type_not_blank
        CHECK (btrim(event_type) <> ''),
    CONSTRAINT event_mentions_statement_not_blank
        CHECK (btrim(statement) <> ''),
    CONSTRAINT event_mentions_modality_not_blank
        CHECK (btrim(modality) <> ''),
    CONSTRAINT event_mentions_trigger_object
        CHECK (trigger IS NULL OR jsonb_typeof(trigger) = 'object'),
    CONSTRAINT event_mentions_arguments_array
        CHECK (jsonb_typeof(arguments) = 'array'),
    CONSTRAINT event_mentions_time_object
        CHECK (jsonb_typeof(event_time) = 'object'),
    CONSTRAINT event_mentions_evidence_array
        CHECK (
            jsonb_typeof(evidence) = 'array'
            AND jsonb_array_length(evidence) > 0
        )
);

CREATE INDEX event_mentions_type_idx
    ON event_mentions (event_type);
