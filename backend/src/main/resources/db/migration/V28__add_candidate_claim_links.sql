-- Stage 6 (RC-07): article relation claims as a second source of candidate pairs.
-- candidate_claim_links projects event-relation-claim.changed.v1. It has no FK to
-- candidate_event_facts: a link may arrive before the facts of its Events.

CREATE TABLE candidate_claim_links (
    link_id UUID PRIMARY KEY,
    cause_event_id UUID NOT NULL,
    effect_event_id UUID NOT NULL,
    status VARCHAR(16) NOT NULL,
    strongest_kind VARCHAR(16),
    publisher_count INTEGER NOT NULL,
    link_fingerprint CHAR(64) NOT NULL,
    version BIGINT NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,

    CONSTRAINT candidate_claim_links_pair_key UNIQUE (cause_event_id, effect_event_id),
    CONSTRAINT candidate_claim_links_not_self CHECK (cause_event_id <> effect_event_id),
    CONSTRAINT candidate_claim_links_status CHECK (
        (status = 'ACTIVE' AND strongest_kind IN ('EXPLICIT', 'IMPLIED'))
        OR (status = 'REMOVED' AND strongest_kind IS NULL)
    ),
    CONSTRAINT candidate_claim_links_publishers CHECK (publisher_count >= 0),
    CONSTRAINT candidate_claim_links_hash CHECK (link_fingerprint ~ '^[0-9a-f]{64}$'),
    CONSTRAINT candidate_claim_links_version CHECK (version > 0)
);
CREATE INDEX candidate_claim_links_effect_idx ON candidate_claim_links (effect_event_id) WHERE status = 'ACTIVE';
CREATE INDEX candidate_claim_links_cause_idx ON candidate_claim_links (cause_event_id) WHERE status = 'ACTIVE';

-- Claim pairs are selected outside the bounded pool and may share no entity with the target.
ALTER TABLE candidate_search_runs
    ADD COLUMN claim_source_count INTEGER NOT NULL DEFAULT 0,
    DROP CONSTRAINT candidate_search_runs_pool_counts,
    ADD CONSTRAINT candidate_search_runs_pool_counts CHECK (
        pool_size_before >= 0 AND pool_size_after >= 0 AND pool_size_after <= pool_size_before
        AND claim_source_count >= 0
        AND selected_count >= 0 AND selected_count <= pool_size_after + claim_source_count
        AND retained_not_selected_count >= 0
    );

ALTER TABLE candidate_selection_results
    ADD COLUMN origin VARCHAR(32) NOT NULL DEFAULT 'SEARCH',
    ADD CONSTRAINT candidate_selection_origin CHECK (origin IN ('SEARCH', 'ARTICLE_CLAIM', 'SEARCH+ARTICLE_CLAIM')),
    DROP CONSTRAINT candidate_selection_scores,
    ADD CONSTRAINT candidate_selection_scores CHECK (
        score BETWEEN 0 AND 1 AND temporal_proximity_score BETWEEN 0 AND 1
        AND entity_overlap_score BETWEEN 0 AND 1 AND type_compatibility_score BETWEEN 0 AND 1
        AND time_distance_seconds >= 0
        AND (shared_entity_count > 0 OR (origin <> 'SEARCH' AND shared_entity_count = 0))
    );
