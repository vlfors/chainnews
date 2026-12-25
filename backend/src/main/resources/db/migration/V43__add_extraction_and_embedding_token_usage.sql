-- REL-32: provider-reported token usage of extraction (first call + required-role repair) and embedding calls.
-- NULL means the provider did not report it or the row predates REL-32.
ALTER TABLE event_extraction_runs
    ADD COLUMN input_tokens INTEGER,
    ADD COLUMN output_tokens INTEGER,
    ADD COLUMN cached_input_tokens INTEGER,
    ADD COLUMN model_calls INTEGER,
    ADD CONSTRAINT event_extraction_runs_tokens CHECK (
        (input_tokens IS NULL OR input_tokens >= 0)
        AND (output_tokens IS NULL OR output_tokens >= 0)
        AND (cached_input_tokens IS NULL OR cached_input_tokens >= 0)
        AND (model_calls IS NULL OR model_calls >= 1)
    );

ALTER TABLE event_mention_embeddings
    ADD COLUMN input_tokens INTEGER,
    ADD CONSTRAINT event_mention_embeddings_tokens CHECK (input_tokens IS NULL OR input_tokens >= 0);
