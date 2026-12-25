ALTER TABLE causal_model_review_requests
    DROP CONSTRAINT causal_model_review_admission_outcome;

ALTER TABLE causal_model_review_requests
    ADD CONSTRAINT causal_model_review_admission_outcome CHECK (
        admission_outcome IN ('LEGACY', 'PRIMARY', 'MECHANISM_DISCOVERY', 'RECALL_AUDIT', 'DEFER')
    );
