-- REL-153/154: paid-window pauses are resumable scheduling states and contract failures remain diagnosable.

ALTER TABLE causal_open_model_review_work
    ADD COLUMN last_error_stage VARCHAR(32),
    ADD COLUMN last_error_detail VARCHAR(512);

-- Historical open analyses reached FAILED because PaidBudgetBlockedException was handled as a technical retry.
-- Paid admission rejects before the physical provider call, so these rows are safe to resume in a later run.
UPDATE causal_open_hypothesis_work
SET status='BUDGET_BLOCKED',
    attempt_count=0,
    available_at=CURRENT_TIMESTAMP,
    claimed_until=NULL,
    claim_token=NULL,
    provider_dispatched_at=NULL,
    last_error_code='RECOVERED_PAID_BUDGET_BLOCK',
    completion_code=NULL,
    completed_at=NULL
WHERE status='FAILED'
  AND last_error_code='PAIDBUDGETBLOCKEDEXCEPTION';
