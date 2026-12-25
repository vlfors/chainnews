-- REL-61: pair-level key of a Terra/Sol review (independent of the target group). A later request with the same
-- key reuses the earlier verdict instead of calling the model; reused_from_review_id marks such copies.
CREATE TABLE causal_model_review_keys (
    review_id              UUID         PRIMARY KEY REFERENCES causal_model_reviews (review_id),
    hypothesis_id          UUID         NOT NULL,
    model_tier             VARCHAR(16)  NOT NULL,
    review_key             CHAR(64)     NOT NULL,
    reused_from_review_id  UUID         REFERENCES causal_model_reviews (review_id),
    recorded_at            TIMESTAMPTZ  NOT NULL
);
CREATE INDEX causal_model_review_keys_lookup_idx ON causal_model_review_keys (hypothesis_id, model_tier, review_key);
CREATE TRIGGER causal_model_review_keys_immutable
    BEFORE UPDATE OR DELETE ON causal_model_review_keys
    FOR EACH ROW EXECUTE FUNCTION validation_row_immutable();
