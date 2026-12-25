-- REL-68: legacy claims stay contract_version 1. Semantic propositions are version 2
-- and are not reinterpreted as EXPLICIT/IMPLIED.
ALTER TABLE event_relation_claims
    ADD COLUMN contract_version INTEGER NOT NULL DEFAULT 1,
    ADD COLUMN author_presents_as_explanation BOOLEAN,
    ADD COLUMN polarity VARCHAR(16),
    ADD COLUMN extractor_contract_version VARCHAR(64);

ALTER TABLE event_relation_claims ALTER COLUMN kind DROP NOT NULL;
ALTER TABLE event_relation_claims ALTER COLUMN cue DROP NOT NULL;
ALTER TABLE event_relation_claims DROP CONSTRAINT event_relation_claims_kind_check;
ALTER TABLE event_relation_claims DROP CONSTRAINT event_relation_claims_cue_not_blank;

ALTER TABLE event_relation_claims
    ADD CONSTRAINT event_relation_claims_contract_check CHECK (
        (contract_version = 1
            AND kind IN ('EXPLICIT', 'IMPLIED')
            AND cue IS NOT NULL AND btrim(cue) <> ''
            AND author_presents_as_explanation IS NULL
            AND polarity IS NULL
            AND extractor_contract_version IS NULL)
        OR
        (contract_version = 2
            AND kind IS NULL
            AND author_presents_as_explanation IS NOT NULL
            AND polarity IN ('SUPPORTS', 'DENIES')
            AND extractor_contract_version IS NOT NULL
            AND btrim(extractor_contract_version) <> ''
            AND (cue IS NULL OR btrim(cue) <> ''))
    );

CREATE UNIQUE INDEX event_relation_claims_proposition_key
    ON event_relation_claims (extraction_run_id, cause_mention_id, effect_mention_id)
    WHERE contract_version = 2;

-- Positive propositions projected to canonical Events. Separate from the v1 claim link.
CREATE TABLE event_relation_proposition_links (
    id UUID NOT NULL,
    cause_event_id UUID NOT NULL,
    effect_event_id UUID NOT NULL,
    status VARCHAR(16) NOT NULL,
    proposition_ids UUID[] NOT NULL,
    positive_count INTEGER NOT NULL,
    link_fingerprint CHAR(64) NOT NULL,
    version BIGINT NOT NULL,
    contract_version INTEGER NOT NULL DEFAULT 2,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,

    CONSTRAINT event_relation_proposition_links_pk
        PRIMARY KEY (cause_event_id, effect_event_id),
    CONSTRAINT event_relation_proposition_links_id_key UNIQUE (id),
    CONSTRAINT event_relation_proposition_links_cause_fk
        FOREIGN KEY (cause_event_id) REFERENCES events (id),
    CONSTRAINT event_relation_proposition_links_effect_fk
        FOREIGN KEY (effect_event_id) REFERENCES events (id),
    CONSTRAINT event_relation_proposition_links_status_check CHECK (
        (status = 'ACTIVE' AND cause_event_id <> effect_event_id AND cardinality(proposition_ids) > 0
            AND positive_count > 0)
        OR (status = 'REMOVED' AND cardinality(proposition_ids) = 0 AND positive_count = 0)
    ),
    CONSTRAINT event_relation_proposition_links_contract_check CHECK (contract_version = 2),
    CONSTRAINT event_relation_proposition_links_fingerprint_check
        CHECK (link_fingerprint ~ '^[0-9a-f]{64}$'),
    CONSTRAINT event_relation_proposition_links_version_positive CHECK (version > 0)
);

CREATE INDEX event_relation_proposition_links_effect_idx
    ON event_relation_proposition_links (effect_event_id);

CREATE TABLE candidate_proposition_links (
    link_id UUID PRIMARY KEY,
    cause_event_id UUID NOT NULL,
    effect_event_id UUID NOT NULL,
    status VARCHAR(16) NOT NULL,
    positive_count INTEGER NOT NULL,
    link_fingerprint CHAR(64) NOT NULL,
    version BIGINT NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,

    CONSTRAINT candidate_proposition_links_pair_key UNIQUE (cause_event_id, effect_event_id),
    CONSTRAINT candidate_proposition_links_not_self CHECK (cause_event_id <> effect_event_id),
    CONSTRAINT candidate_proposition_links_status CHECK (
        (status = 'ACTIVE' AND positive_count > 0)
        OR (status = 'REMOVED' AND positive_count = 0)
    ),
    CONSTRAINT candidate_proposition_links_hash CHECK (link_fingerprint ~ '^[0-9a-f]{64}$'),
    CONSTRAINT candidate_proposition_links_version CHECK (version > 0)
);
CREATE INDEX candidate_proposition_links_effect_idx
    ON candidate_proposition_links (effect_event_id) WHERE status = 'ACTIVE';

-- REL-71: temporal evidence beside the legacy time_basis. Version 1 rows leave the new columns empty.
ALTER TABLE candidate_event_facts
    ADD COLUMN temporal_kind VARCHAR(32),
    ADD COLUMN temporal_contract_version INTEGER NOT NULL DEFAULT 1,
    ADD COLUMN temporal_provenance TEXT,
    ADD COLUMN relative_order TEXT,
    ADD COLUMN observation_time TIMESTAMPTZ,
    ADD CONSTRAINT candidate_event_facts_temporal_kind CHECK (
        temporal_kind IS NULL OR temporal_kind IN ('STATED_INTERVAL', 'OBSERVATION_TIME', 'RELATIVE_ORDER', 'UNKNOWN')
    ),
    ADD CONSTRAINT candidate_event_facts_temporal_version CHECK (temporal_contract_version IN (1, 2));

-- REL-68/71 discovery origins and the separate unknown-time quota.
ALTER TABLE candidate_selection_results DROP CONSTRAINT candidate_selection_origin;
ALTER TABLE candidate_selection_results ADD CONSTRAINT candidate_selection_origin CHECK (
    origin IN ('SEARCH', 'ARTICLE_CLAIM', 'SEARCH+ARTICLE_CLAIM', 'PROPOSITION', 'UNKNOWN_TIME')
);

ALTER TABLE relation_hypothesis_discoveries DROP CONSTRAINT relation_hypothesis_discoveries_origin;
ALTER TABLE relation_hypothesis_discoveries ADD CONSTRAINT relation_hypothesis_discoveries_origin CHECK (
    origin IN ('SEARCH', 'ARTICLE_CLAIM', 'SEARCH+ARTICLE_CLAIM', 'PROPOSITION', 'UNKNOWN_TIME')
);

ALTER TABLE candidate_search_runs
    ADD COLUMN supplemental_source_count INTEGER NOT NULL DEFAULT 0;
ALTER TABLE candidate_search_runs DROP CONSTRAINT candidate_search_runs_pool_counts;
ALTER TABLE candidate_search_runs ADD CONSTRAINT candidate_search_runs_pool_counts CHECK (
    pool_size_before >= 0 AND pool_size_after >= 0 AND pool_size_after <= pool_size_before
    AND claim_source_count >= 0
    AND supplemental_source_count >= 0
    AND selected_count >= 0
    AND selected_count <= pool_size_after + claim_source_count + supplemental_source_count
    AND retained_not_selected_count >= 0
);
