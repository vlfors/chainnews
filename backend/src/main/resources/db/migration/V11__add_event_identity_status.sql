-- Events created from stable but unconfirmed entity IDs remain queryable while
-- retaining an explicit boundary that downstream projections can filter on.

ALTER TABLE events
    ADD COLUMN identity_status VARCHAR(16) NOT NULL DEFAULT 'CONFIRMED';

ALTER TABLE events
    ADD CONSTRAINT events_identity_status_check
        CHECK (identity_status IN ('CONFIRMED', 'PROVISIONAL'));

CREATE INDEX events_identity_status_idx
    ON events (identity_status, canonical_type, created_at DESC);
