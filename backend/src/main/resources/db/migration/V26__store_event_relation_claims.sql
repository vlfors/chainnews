-- Stage 6 (RC-04): relation claims an article asserts between two of its extracted mentions.
-- Claims are immutable and belong to one extraction run, like the mentions they link. They record
-- that the article makes the claim; causal analysis and validation decide whether it holds.

CREATE TABLE event_relation_claims (
    id UUID PRIMARY KEY,
    extraction_run_id UUID NOT NULL,
    claim_index INTEGER NOT NULL,
    cause_mention_id UUID NOT NULL,
    effect_mention_id UUID NOT NULL,
    kind VARCHAR(16) NOT NULL,
    cue TEXT NOT NULL,
    attribution VARCHAR(16) NOT NULL,
    attributed_to TEXT,
    hedged BOOLEAN NOT NULL,
    negated BOOLEAN NOT NULL,
    mechanism TEXT,
    evidence JSONB NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,

    CONSTRAINT event_relation_claims_run_fk
        FOREIGN KEY (extraction_run_id)
        REFERENCES event_extraction_runs (id)
        ON DELETE CASCADE,
    CONSTRAINT event_relation_claims_cause_fk
        FOREIGN KEY (cause_mention_id)
        REFERENCES event_mentions (id)
        ON DELETE CASCADE,
    CONSTRAINT event_relation_claims_effect_fk
        FOREIGN KEY (effect_mention_id)
        REFERENCES event_mentions (id)
        ON DELETE CASCADE,
    CONSTRAINT event_relation_claims_run_index_key
        UNIQUE (extraction_run_id, claim_index),
    CONSTRAINT event_relation_claims_pair_key
        UNIQUE (extraction_run_id, cause_mention_id, effect_mention_id, kind),
    CONSTRAINT event_relation_claims_index_non_negative
        CHECK (claim_index >= 0),
    CONSTRAINT event_relation_claims_distinct_mentions
        CHECK (cause_mention_id <> effect_mention_id),
    CONSTRAINT event_relation_claims_kind_check
        CHECK (kind IN ('EXPLICIT', 'IMPLIED')),
    CONSTRAINT event_relation_claims_attribution_check
        CHECK (
            (attribution = 'AUTHOR' AND attributed_to IS NULL)
            OR (attribution = 'ATTRIBUTED' AND btrim(attributed_to) <> '')
        ),
    CONSTRAINT event_relation_claims_cue_not_blank
        CHECK (btrim(cue) <> ''),
    CONSTRAINT event_relation_claims_evidence_array
        CHECK (
            jsonb_typeof(evidence) = 'array'
            AND jsonb_array_length(evidence) > 0
        )
);

CREATE INDEX event_relation_claims_cause_idx
    ON event_relation_claims (cause_mention_id);

CREATE INDEX event_relation_claims_effect_idx
    ON event_relation_claims (effect_mention_id);
