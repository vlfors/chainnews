-- Immutable history of the public candidate facts and of the evidence set of
-- every Event membership version. Causal analysis reads exact historical
-- versions from here instead of the mutable latest state.

CREATE TABLE event_candidate_facts_history (
    event_id UUID NOT NULL REFERENCES events (id),
    event_facts_version BIGINT NOT NULL,
    facts_fingerprint CHAR(64) NOT NULL,
    facts JSONB NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,

    CONSTRAINT event_candidate_facts_history_pk
        PRIMARY KEY (event_id, event_facts_version),
    CONSTRAINT event_candidate_facts_history_version_positive
        CHECK (event_facts_version > 0),
    CONSTRAINT event_candidate_facts_history_hash
        CHECK (facts_fingerprint ~ '^[0-9a-f]{64}$'),
    CONSTRAINT event_candidate_facts_history_object
        CHECK (jsonb_typeof(facts) = 'object')
);

CREATE TABLE event_evidence_history (
    event_id UUID NOT NULL REFERENCES events (id),
    membership_version BIGINT NOT NULL,
    evidence_set_fingerprint CHAR(64) NOT NULL,
    items JSONB NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,

    CONSTRAINT event_evidence_history_pk
        PRIMARY KEY (event_id, membership_version),
    CONSTRAINT event_evidence_history_version_non_negative
        CHECK (membership_version >= 0),
    CONSTRAINT event_evidence_history_hash
        CHECK (evidence_set_fingerprint ~ '^[0-9a-f]{64}$'),
    CONSTRAINT event_evidence_history_items_array
        CHECK (jsonb_typeof(items) = 'array')
);

-- Single row marking that every Event that existed before history has a
-- baseline facts/evidence entry.
CREATE TABLE event_history_backfill_state (
    singleton BOOLEAN PRIMARY KEY DEFAULT TRUE,
    completed_at TIMESTAMPTZ NOT NULL,
    processed_count BIGINT NOT NULL,
    skipped_count BIGINT NOT NULL,

    CONSTRAINT event_history_backfill_singleton CHECK (singleton),
    CONSTRAINT event_history_backfill_counts
        CHECK (processed_count >= 0 AND skipped_count >= 0)
);
