-- REL-80: a crashed worker must not hold the single-payer row forever.
ALTER TABLE causal_model_review_payers
    ADD COLUMN lease_until TIMESTAMPTZ;

UPDATE causal_model_review_payers
SET lease_until = claimed_at + INTERVAL '5 minutes'
WHERE lease_until IS NULL;

ALTER TABLE causal_model_review_payers
    ALTER COLUMN lease_until SET NOT NULL;
