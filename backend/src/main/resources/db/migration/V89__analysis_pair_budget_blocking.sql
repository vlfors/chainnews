-- Paid-dispatch quotas are recoverable budget outcomes, not technical analysis failures.
ALTER TABLE causal_group_pairs
    DROP CONSTRAINT causal_group_pairs_status,
    ADD CONSTRAINT causal_group_pairs_status
        CHECK (status IN ('PENDING', 'COMPLETED', 'STALE', 'FAILED', 'BUDGET_BLOCKED'));

ALTER TABLE causal_target_groups
    DROP CONSTRAINT causal_target_groups_status,
    ADD CONSTRAINT causal_target_groups_status
        CHECK (status IN ('READY', 'CLAIMED', 'COMPLETED', 'SUPERSEDED', 'FAILED', 'BUDGET_BLOCKED'));

ALTER TABLE causal_open_hypothesis_work
    DROP CONSTRAINT causal_open_hypothesis_work_status,
    ADD CONSTRAINT causal_open_hypothesis_work_status
        CHECK (status IN ('READY', 'CLAIMED', 'COMPLETED', 'FAILED', 'BUDGET_BLOCKED'));
