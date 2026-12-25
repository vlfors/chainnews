-- Model reviews are immutable. Their delivery/application result is an independent immutable audit fact.
CREATE TABLE causal_model_review_applications (
    review_id UUID PRIMARY KEY REFERENCES causal_model_reviews (review_id),
    hypothesis_id UUID NOT NULL REFERENCES relation_hypotheses (hypothesis_id),
    prior_decision_id UUID NOT NULL REFERENCES causal_decisions (decision_id),
    outcome VARCHAR(16) NOT NULL,
    recorded_at TIMESTAMPTZ NOT NULL,
    CONSTRAINT causal_model_review_applications_outcome CHECK (outcome IN ('APPLIED', 'STALE'))
);

CREATE INDEX causal_model_review_applications_hypothesis_idx
    ON causal_model_review_applications (hypothesis_id, recorded_at DESC);

CREATE TRIGGER causal_model_review_applications_immutable
    BEFORE UPDATE OR DELETE ON causal_model_review_applications
    FOR EACH ROW EXECUTE FUNCTION validation_row_immutable();
