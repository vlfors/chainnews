-- REL-83: one row per stale causal group. The outcome is decided under the group lock
-- and inserted in the same transaction, so a crash retries the request instead of
-- looking like a duplicate that skips the dirty mark.
CREATE TABLE candidate_target_refresh_requests (
    group_id UUID PRIMARY KEY,
    target_event_id UUID NOT NULL,
    stale_target_generation BIGINT NOT NULL,
    outcome VARCHAR(32) NOT NULL,
    correlation_id UUID NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT candidate_target_refresh_generation CHECK (stale_target_generation >= 0),
    CONSTRAINT candidate_target_refresh_outcome CHECK (
        outcome IN ('REQUESTED', 'SKIPPED_ALREADY_DIRTY', 'SKIPPED_NEWER_MANIFEST')
    )
);
