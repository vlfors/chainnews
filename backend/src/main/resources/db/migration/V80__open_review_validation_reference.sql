-- REL-126: validation decisions may be authorized by either legacy or open-endpoint model review history.
ALTER TABLE causal_decisions
    ADD COLUMN open_review_id UUID REFERENCES causal_open_model_reviews(review_id),
    ADD CONSTRAINT causal_decisions_review_authority CHECK (
        (authority='LLM' AND ((review_id IS NOT NULL) <> (open_review_id IS NOT NULL)))
        OR (authority<>'LLM' AND review_id IS NULL AND open_review_id IS NULL)) NOT VALID;

CREATE UNIQUE INDEX causal_decisions_open_review_idx
    ON causal_decisions(open_review_id) WHERE open_review_id IS NOT NULL;
