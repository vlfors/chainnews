-- REL-31: typed relations between canonical entities. They widen candidate retrieval (an issuer and its
-- security, a fund and its underlying asset) and never merge identities.
CREATE TABLE entity_relations (
    id UUID PRIMARY KEY,
    from_entity_id UUID NOT NULL REFERENCES entities (id),
    to_entity_id UUID NOT NULL REFERENCES entities (id),
    relation_type VARCHAR(32) NOT NULL,
    source VARCHAR(32) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,

    CONSTRAINT entity_relations_unique UNIQUE (from_entity_id, to_entity_id, relation_type),
    CONSTRAINT entity_relations_type CHECK (relation_type IN ('ISSUER_OF', 'UNDERLYING_ASSET_OF')),
    CONSTRAINT entity_relations_not_self CHECK (from_entity_id <> to_entity_id)
);

CREATE INDEX entity_relations_to_idx ON entity_relations (to_entity_id);
