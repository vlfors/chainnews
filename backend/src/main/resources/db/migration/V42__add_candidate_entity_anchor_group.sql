-- REL-31: anchor group of a projected entity (issuer ↔ security, fund ↔ underlying asset). NULL when the entity
-- has no typed relation; search treats entities of one group as a shared anchor without merging them.
ALTER TABLE candidate_event_entities ADD COLUMN anchor_group_key CHAR(64);

ALTER TABLE candidate_event_entities ADD CONSTRAINT candidate_event_entities_anchor_group_key
    CHECK (anchor_group_key IS NULL OR anchor_group_key ~ '^[0-9a-f]{64}$');

CREATE INDEX candidate_event_entities_anchor_group_idx
    ON candidate_event_entities (anchor_group_key) WHERE anchor_group_key IS NOT NULL;
