-- REL-103: a claim lease and a material-change debounce are different clocks.
ALTER TABLE candidate_target_state
    ADD COLUMN claimed_revision BIGINT,
    ADD COLUMN dirty_not_before TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    ADD CONSTRAINT candidate_target_claimed_revision CHECK (
        claimed_revision IS NULL
        OR (claimed_revision > processed_revision AND claimed_revision <= dirty_revision)
    );
