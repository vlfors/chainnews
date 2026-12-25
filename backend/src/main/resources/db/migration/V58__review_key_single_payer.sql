-- REL-80: one fresh payer per hypothesis, tier and review key. Reused copies are separate rows.
CREATE TABLE causal_model_review_payers (
    hypothesis_id UUID NOT NULL,
    model_tier VARCHAR(16) NOT NULL,
    review_key CHAR(64) NOT NULL,
    claimed_at TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (hypothesis_id, model_tier, review_key)
);
