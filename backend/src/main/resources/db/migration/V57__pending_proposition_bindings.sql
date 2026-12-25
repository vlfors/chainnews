-- REL-78: a proposition with exactly one canonical side. Not an active relation.
CREATE TABLE event_relation_proposition_pending (
    id UUID PRIMARY KEY,
    proposition_id UUID NOT NULL UNIQUE,
    status VARCHAR(32) NOT NULL,
    resolved_event_id UUID NOT NULL REFERENCES events (id),
    unresolved_mention_id UUID NOT NULL,
    unresolved_side VARCHAR(8) NOT NULL,
    admissible_event_ids UUID[] NOT NULL,
    binding_fingerprint CHAR(64) NOT NULL,
    version BIGINT NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT event_relation_proposition_pending_status CHECK (
        status IN ('PENDING_CAUSE_BINDING', 'PENDING_EFFECT_BINDING', 'RETIRED')
    ),
    CONSTRAINT event_relation_proposition_pending_side CHECK (unresolved_side IN ('CAUSE', 'EFFECT')),
    CONSTRAINT event_relation_proposition_pending_version CHECK (version > 0),
    CONSTRAINT event_relation_proposition_pending_hash CHECK (binding_fingerprint ~ '^[0-9a-f]{64}$')
);

CREATE TABLE candidate_proposition_pending (
    binding_id UUID PRIMARY KEY,
    proposition_id UUID NOT NULL,
    status VARCHAR(32) NOT NULL,
    resolved_event_id UUID NOT NULL,
    unresolved_mention_id UUID NOT NULL,
    unresolved_side VARCHAR(8) NOT NULL,
    admissible_event_ids UUID[] NOT NULL,
    binding_fingerprint CHAR(64) NOT NULL,
    version BIGINT NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT candidate_proposition_pending_status CHECK (
        status IN ('PENDING_CAUSE_BINDING', 'PENDING_EFFECT_BINDING', 'RETIRED')
    ),
    CONSTRAINT candidate_proposition_pending_version CHECK (version > 0),
    CONSTRAINT candidate_proposition_pending_hash CHECK (binding_fingerprint ~ '^[0-9a-f]{64}$')
);

CREATE INDEX candidate_proposition_pending_resolved_idx
    ON candidate_proposition_pending (resolved_event_id)
    WHERE status IN ('PENDING_CAUSE_BINDING', 'PENDING_EFFECT_BINDING');

ALTER TABLE candidate_selection_results DROP CONSTRAINT candidate_selection_origin;
ALTER TABLE candidate_selection_results ADD CONSTRAINT candidate_selection_origin CHECK (
    origin IN ('SEARCH', 'ARTICLE_CLAIM', 'SEARCH+ARTICLE_CLAIM', 'PROPOSITION', 'UNKNOWN_TIME',
        'IMPACT_EXPOSURE', 'SEARCH+IMPACT_EXPOSURE', 'ARTICLE_CLAIM+IMPACT_EXPOSURE',
        'SEARCH+ARTICLE_CLAIM+IMPACT_EXPOSURE', 'PROPOSITION+IMPACT_EXPOSURE', 'UNKNOWN_TIME+IMPACT_EXPOSURE',
        'PROPOSITION_PENDING_BINDING', 'PROPOSITION_PENDING_BINDING+IMPACT_EXPOSURE')
);

ALTER TABLE relation_hypothesis_discoveries DROP CONSTRAINT relation_hypothesis_discoveries_origin;
ALTER TABLE relation_hypothesis_discoveries ADD CONSTRAINT relation_hypothesis_discoveries_origin CHECK (
    origin IN ('SEARCH', 'ARTICLE_CLAIM', 'SEARCH+ARTICLE_CLAIM', 'PROPOSITION', 'UNKNOWN_TIME',
        'IMPACT_EXPOSURE', 'SEARCH+IMPACT_EXPOSURE', 'ARTICLE_CLAIM+IMPACT_EXPOSURE',
        'SEARCH+ARTICLE_CLAIM+IMPACT_EXPOSURE', 'PROPOSITION+IMPACT_EXPOSURE', 'UNKNOWN_TIME+IMPACT_EXPOSURE',
        'PROPOSITION_PENDING_BINDING', 'PROPOSITION_PENDING_BINDING+IMPACT_EXPOSURE')
);
