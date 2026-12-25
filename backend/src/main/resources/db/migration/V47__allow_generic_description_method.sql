-- REL-44: a value that describes instead of naming («the stock», «a branch») gets no entity.
ALTER TABLE mention_entity_resolutions DROP CONSTRAINT mention_entity_resolutions_method;
ALTER TABLE mention_entity_resolutions ADD CONSTRAINT mention_entity_resolutions_method CHECK (method IS NULL OR method IN (
    'CATALOG_EXACT', 'CATALOG_ROLE_PREFERENCE', 'FUZZY_CANDIDATES', 'AMBIGUOUS_EXACT', 'PROVISIONAL_NEW',
    'PROVISIONAL_VARIANT', 'GENERIC_DESCRIPTION', 'LLM_ASSISTED', 'MANUAL'));
