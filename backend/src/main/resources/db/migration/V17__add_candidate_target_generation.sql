-- Strictly increasing order of target runs that survives projection rebuilds:
-- the sequence is never reset when candidate rows are recreated.
ALTER TABLE candidate_search_runs ADD COLUMN target_generation BIGSERIAL;

ALTER TABLE candidate_search_runs
    ADD CONSTRAINT candidate_search_runs_target_generation_key UNIQUE (target_generation);
