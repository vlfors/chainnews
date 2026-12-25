-- Final-verdict idempotency is model, schema and review key. Legacy rows keep the prompt identity.
ALTER TABLE causal_model_reviews
    ADD COLUMN review_key CHAR(64),
    ADD CONSTRAINT causal_model_reviews_review_key_hex CHECK (
        review_key IS NULL OR review_key ~ '^[0-9a-f]{64}$'
    );

ALTER TABLE causal_model_reviews DROP CONSTRAINT causal_model_reviews_idempotency_key;

CREATE UNIQUE INDEX causal_model_reviews_legacy_idempotency_idx
    ON causal_model_reviews (hypothesis_id, input_fingerprint, model_tier, prompt_version)
    WHERE review_key IS NULL;

CREATE UNIQUE INDEX causal_model_reviews_final_idempotency_idx
    ON causal_model_reviews (hypothesis_id, model, schema_version, review_key)
    WHERE review_key IS NOT NULL;
