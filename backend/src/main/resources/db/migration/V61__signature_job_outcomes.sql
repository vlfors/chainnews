ALTER TABLE impact_signature_jobs DROP CONSTRAINT impact_signature_jobs_status;
ALTER TABLE impact_signature_jobs ADD CONSTRAINT impact_signature_jobs_status CHECK (
    status IN ('PENDING', 'DONE', 'SUCCESS', 'RETRY', 'FAILED', 'BUDGET_BLOCKED')
);
