-- V57 allows PROPOSITION_PENDING_BINDING+IMPACT_EXPOSURE (43 characters) and
-- SEARCH+ARTICLE_CLAIM+IMPACT_EXPOSURE (35). Both origin columns were still
-- VARCHAR(32), so the merged row failed with SQLState 22001 and the newer
-- revision was recorded as a terminal data-integrity error.

ALTER TABLE candidate_selection_results ALTER COLUMN origin TYPE VARCHAR(64);
ALTER TABLE relation_hypothesis_discoveries ALTER COLUMN origin TYPE VARCHAR(64);
