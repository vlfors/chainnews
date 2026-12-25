ALTER TABLE candidate_search_runs
    ADD COLUMN corpus_watermark TEXT NOT NULL DEFAULT 'legacy-unrecorded';

ALTER TABLE candidate_search_runs
    ADD CONSTRAINT candidate_search_runs_corpus_watermark_nonempty
        CHECK (btrim(corpus_watermark) <> '');

COMMENT ON COLUMN candidate_search_runs.corpus_watermark IS
    'Opaque PostgreSQL WAL position captured when the production search run is persisted; legacy-unrecorded marks rows written before V82 or by compatibility fixtures.';
