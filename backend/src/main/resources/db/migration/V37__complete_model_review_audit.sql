-- Complete the immutable Luna -> Terra -> Sol trace and link authoritative LLM decisions
-- to the exact review that produced them.
ALTER TABLE causal_model_review_requests
    ADD COLUMN correlation_id UUID,
    ADD COLUMN causation_id UUID;

UPDATE causal_model_review_requests
SET correlation_id = decision_id,
    causation_id = decision_id
WHERE correlation_id IS NULL OR causation_id IS NULL;

ALTER TABLE causal_model_review_requests
    ALTER COLUMN correlation_id SET NOT NULL,
    ALTER COLUMN causation_id SET NOT NULL;

ALTER TABLE causal_model_reviews
    ADD COLUMN correlation_id UUID,
    ADD COLUMN causation_id UUID;

UPDATE causal_model_reviews review
SET correlation_id = request.correlation_id,
    causation_id = request.request_id
FROM causal_model_review_requests request
WHERE request.hypothesis_id = review.hypothesis_id
  AND request.analysis_id = review.analysis_id
  AND request.candidate_id = review.candidate_id
  AND request.next_tier = review.model_tier
  AND review.correlation_id IS NULL;

UPDATE causal_model_reviews
SET correlation_id = hypothesis_id,
    causation_id = review_id
WHERE correlation_id IS NULL OR causation_id IS NULL;

ALTER TABLE causal_model_reviews
    ALTER COLUMN correlation_id SET NOT NULL,
    ALTER COLUMN causation_id SET NOT NULL;

CREATE INDEX causal_model_reviews_correlation_idx
    ON causal_model_reviews (correlation_id, reviewed_at);

ALTER TABLE causal_decisions
    ADD COLUMN review_id UUID REFERENCES causal_model_reviews (review_id);

UPDATE causal_decisions decision
SET review_id = application.review_id
FROM causal_model_review_applications application
JOIN causal_decisions prior ON prior.decision_id = application.prior_decision_id
WHERE application.outcome = 'APPLIED'
  AND decision.authority = 'LLM'
  AND decision.hypothesis_id = application.hypothesis_id
  AND decision.decision_version = prior.decision_version + 1;

CREATE UNIQUE INDEX causal_decisions_review_key
    ON causal_decisions (review_id)
    WHERE review_id IS NOT NULL;
