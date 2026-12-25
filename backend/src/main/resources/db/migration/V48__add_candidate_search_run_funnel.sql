-- REL-45: per-run Candidate Discovery funnel (anchors, SQL prefilter reasons, policy, top-K) and the stage that
-- emptied the pool. pool_size_before counts sources after the SQL prefilter; this column shows what came before it.
ALTER TABLE candidate_search_runs ADD COLUMN funnel JSONB NOT NULL DEFAULT '{}'::jsonb;
