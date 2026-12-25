-- REL-38 (RFC ENTITY ENT-07): typed identifiers, kept apart from name aliases. A ticker is unique only together
-- with its venue; the same ticker on another venue or company never merges entities.
CREATE TABLE entity_identifiers (
    id UUID PRIMARY KEY,
    entity_id UUID NOT NULL REFERENCES entities (id),
    scheme VARCHAR(32) NOT NULL,
    venue VARCHAR(64) NOT NULL DEFAULT '',
    value VARCHAR(128) NOT NULL,
    source VARCHAR(32) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,

    CONSTRAINT entity_identifiers_unique UNIQUE (scheme, venue, value),
    CONSTRAINT entity_identifiers_scheme CHECK (scheme IN ('TICKER', 'CHAIN_CONTRACT')),
    CONSTRAINT entity_identifiers_value_not_blank CHECK (btrim(value) <> '')
);

CREATE INDEX entity_identifiers_lookup_idx ON entity_identifiers (scheme, value);

-- A subsidiary is related to, not the same as, its parent (Google / Alphabet).
ALTER TABLE entity_relations DROP CONSTRAINT entity_relations_type;
ALTER TABLE entity_relations ADD CONSTRAINT entity_relations_type
    CHECK (relation_type IN ('ISSUER_OF', 'UNDERLYING_ASSET_OF', 'SUBSIDIARY_OF'));

-- A candidate may now be found through an identifier.
ALTER TABLE mention_entity_resolution_candidates DROP CONSTRAINT mention_entity_resolution_candidates_match_check;
ALTER TABLE mention_entity_resolution_candidates ADD CONSTRAINT mention_entity_resolution_candidates_match_check
    CHECK (match_kind IN ('CANONICAL_NAME', 'CONFIRMED_ALIAS', 'IDENTIFIER'));
