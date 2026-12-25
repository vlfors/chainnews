-- REL-35 (RFC ENTITY ENT-04): how each mention -> entity decision was reached, apart from its status, and the
-- article fragment it was read from. NULL for rows written before REL-35.
ALTER TABLE mention_entity_resolutions
    ADD COLUMN method VARCHAR(32),
    ADD COLUMN evidence JSONB,
    ADD CONSTRAINT mention_entity_resolutions_method CHECK (method IS NULL OR method IN (
        'CATALOG_EXACT', 'CATALOG_ROLE_PREFERENCE', 'FUZZY_CANDIDATES', 'AMBIGUOUS_EXACT', 'PROVISIONAL_NEW',
        'LLM_ASSISTED', 'MANUAL')),
    ADD CONSTRAINT mention_entity_resolutions_evidence CHECK (evidence IS NULL OR jsonb_typeof(evidence) = 'object');
