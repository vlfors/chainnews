-- Versioned canonical entity and mention-argument resolution audit.

CREATE TABLE entities (
    id UUID PRIMARY KEY,
    entity_type VARCHAR(32) NOT NULL,
    canonical_name TEXT NOT NULL,
    normalized_name TEXT NOT NULL,
    status VARCHAR(16) NOT NULL,
    normalization_version VARCHAR(100) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,

    CONSTRAINT entities_type_name_key
        UNIQUE (entity_type, normalized_name),
    CONSTRAINT entities_type_not_blank
        CHECK (btrim(entity_type) <> ''),
    CONSTRAINT entities_name_not_blank
        CHECK (
            btrim(canonical_name) <> ''
            AND btrim(normalized_name) <> ''
            AND btrim(normalization_version) <> ''
        ),
    CONSTRAINT entities_status_check
        CHECK (status IN ('CANONICAL', 'PROVISIONAL'))
);

CREATE INDEX entities_normalized_name_idx
    ON entities (normalized_name, entity_type)
    WHERE status = 'CANONICAL';

CREATE TABLE entity_aliases (
    id UUID PRIMARY KEY,
    entity_id UUID NOT NULL,
    alias TEXT NOT NULL,
    normalized_alias TEXT NOT NULL,
    status VARCHAR(16) NOT NULL,
    normalization_version VARCHAR(100) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,

    CONSTRAINT entity_aliases_entity_fk
        FOREIGN KEY (entity_id)
        REFERENCES entities (id),
    CONSTRAINT entity_aliases_entity_name_key
        UNIQUE (entity_id, normalized_alias),
    CONSTRAINT entity_aliases_name_not_blank
        CHECK (
            btrim(alias) <> ''
            AND btrim(normalized_alias) <> ''
            AND btrim(normalization_version) <> ''
        ),
    CONSTRAINT entity_aliases_status_check
        CHECK (status IN ('CONFIRMED', 'PROPOSED'))
);

CREATE INDEX entity_aliases_normalized_idx
    ON entity_aliases (normalized_alias, entity_id)
    WHERE status = 'CONFIRMED';

CREATE TABLE mention_entity_resolution_runs (
    id UUID PRIMARY KEY,
    mention_id UUID NOT NULL,
    algorithm_version VARCHAR(100) NOT NULL,
    status VARCHAR(16) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,

    CONSTRAINT mention_entity_resolution_runs_mention_fk
        FOREIGN KEY (mention_id)
        REFERENCES event_mentions (id),
    CONSTRAINT mention_entity_resolution_runs_version_key
        UNIQUE (mention_id, algorithm_version),
    CONSTRAINT mention_entity_resolution_runs_version_not_blank
        CHECK (btrim(algorithm_version) <> ''),
    CONSTRAINT mention_entity_resolution_runs_status_check
        CHECK (status = 'COMPLETED')
);

CREATE TABLE mention_entity_resolutions (
    id UUID PRIMARY KEY,
    run_id UUID NOT NULL,
    argument_index INTEGER NOT NULL,
    role VARCHAR(64) NOT NULL,
    source_name TEXT NOT NULL,
    normalized_name TEXT NOT NULL,
    status VARCHAR(16) NOT NULL,
    selected_entity_id UUID,
    confidence DOUBLE PRECISION NOT NULL,
    reason_codes JSONB NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,

    CONSTRAINT mention_entity_resolutions_run_fk
        FOREIGN KEY (run_id)
        REFERENCES mention_entity_resolution_runs (id)
        ON DELETE CASCADE,
    CONSTRAINT mention_entity_resolutions_entity_fk
        FOREIGN KEY (selected_entity_id)
        REFERENCES entities (id),
    CONSTRAINT mention_entity_resolutions_argument_key
        UNIQUE (run_id, argument_index),
    CONSTRAINT mention_entity_resolutions_index_non_negative
        CHECK (argument_index >= 0),
    CONSTRAINT mention_entity_resolutions_names_not_blank
        CHECK (
            btrim(role) <> ''
            AND btrim(source_name) <> ''
            AND btrim(normalized_name) <> ''
        ),
    CONSTRAINT mention_entity_resolutions_status_check
        CHECK (status IN ('RESOLVED', 'AMBIGUOUS', 'PROVISIONAL')),
    CONSTRAINT mention_entity_resolutions_selected_shape
        CHECK (
            (status = 'AMBIGUOUS' AND selected_entity_id IS NULL)
            OR
            (status <> 'AMBIGUOUS' AND selected_entity_id IS NOT NULL)
        ),
    CONSTRAINT mention_entity_resolutions_confidence_check
        CHECK (confidence >= 0.0 AND confidence <= 1.0),
    CONSTRAINT mention_entity_resolutions_reasons_array
        CHECK (jsonb_typeof(reason_codes) = 'array')
);

CREATE TABLE mention_entity_resolution_candidates (
    resolution_id UUID NOT NULL,
    entity_id UUID NOT NULL,
    rank INTEGER NOT NULL,
    confidence DOUBLE PRECISION NOT NULL,
    match_kind VARCHAR(32) NOT NULL,
    reason_codes JSONB NOT NULL,

    CONSTRAINT mention_entity_resolution_candidates_pk
        PRIMARY KEY (resolution_id, entity_id),
    CONSTRAINT mention_entity_resolution_candidates_resolution_fk
        FOREIGN KEY (resolution_id)
        REFERENCES mention_entity_resolutions (id)
        ON DELETE CASCADE,
    CONSTRAINT mention_entity_resolution_candidates_entity_fk
        FOREIGN KEY (entity_id)
        REFERENCES entities (id),
    CONSTRAINT mention_entity_resolution_candidates_rank_positive
        CHECK (rank > 0),
    CONSTRAINT mention_entity_resolution_candidates_confidence_check
        CHECK (confidence >= 0.0 AND confidence <= 1.0),
    CONSTRAINT mention_entity_resolution_candidates_match_check
        CHECK (match_kind IN ('CANONICAL_NAME', 'CONFIRMED_ALIAS')),
    CONSTRAINT mention_entity_resolution_candidates_reasons_array
        CHECK (jsonb_typeof(reason_codes) = 'array'),
    CONSTRAINT mention_entity_resolution_candidates_rank_key
        UNIQUE (resolution_id, rank)
);
