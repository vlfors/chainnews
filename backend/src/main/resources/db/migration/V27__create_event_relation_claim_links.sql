-- Stage 6 (RC-05): relation claims lifted to canonical Events.
-- A link is derived from the claims of the latest extraction run of each article whose cause and
-- effect mentions both have an active assignment. It is recomputed whenever an assignment of one
-- of its Events changes and is rebuildable from event_relation_claims and assignments.
-- Status SELF_PAIR records that cause and effect resolved to one Event: no link is published.

CREATE TABLE event_relation_claim_links (
    id UUID NOT NULL,
    cause_event_id UUID NOT NULL,
    effect_event_id UUID NOT NULL,
    status VARCHAR(16) NOT NULL,
    claim_ids UUID[] NOT NULL,
    strongest_kind VARCHAR(16),
    publisher_count INTEGER NOT NULL,
    link_fingerprint CHAR(64) NOT NULL,
    version BIGINT NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,

    CONSTRAINT event_relation_claim_links_pk
        PRIMARY KEY (cause_event_id, effect_event_id),
    CONSTRAINT event_relation_claim_links_id_key
        UNIQUE (id),
    CONSTRAINT event_relation_claim_links_cause_fk
        FOREIGN KEY (cause_event_id)
        REFERENCES events (id),
    CONSTRAINT event_relation_claim_links_effect_fk
        FOREIGN KEY (effect_event_id)
        REFERENCES events (id),
    CONSTRAINT event_relation_claim_links_status_check
        CHECK (
            (status = 'ACTIVE' AND cause_event_id <> effect_event_id)
            OR (status = 'SELF_PAIR' AND cause_event_id = effect_event_id)
            OR status = 'REMOVED'
        ),
    CONSTRAINT event_relation_claim_links_claims_check
        CHECK (
            (status = 'REMOVED' AND cardinality(claim_ids) = 0 AND strongest_kind IS NULL)
            OR (status <> 'REMOVED' AND cardinality(claim_ids) > 0
                AND strongest_kind IN ('EXPLICIT', 'IMPLIED'))
        ),
    CONSTRAINT event_relation_claim_links_publisher_count_check
        CHECK (publisher_count >= 0),
    CONSTRAINT event_relation_claim_links_fingerprint_check
        CHECK (link_fingerprint ~ '^[0-9a-f]{64}$'),
    CONSTRAINT event_relation_claim_links_version_positive
        CHECK (version > 0)
);

CREATE INDEX event_relation_claim_links_effect_idx
    ON event_relation_claim_links (effect_event_id);
