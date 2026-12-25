-- REL-42: a legal-form name variant reuses an existing provisional organization.
ALTER TABLE mention_entity_resolutions DROP CONSTRAINT mention_entity_resolutions_method;
ALTER TABLE mention_entity_resolutions ADD CONSTRAINT mention_entity_resolutions_method CHECK (method IS NULL OR method IN (
    'CATALOG_EXACT', 'CATALOG_ROLE_PREFERENCE', 'FUZZY_CANDIDATES', 'AMBIGUOUS_EXACT', 'PROVISIONAL_NEW',
    'PROVISIONAL_VARIANT', 'LLM_ASSISTED', 'MANUAL'));
