-- One aggregate can legitimately emit the same event type more than once.
-- Its domain version makes every change unique and preserves publish order.

ALTER TABLE outbox_events
    DROP CONSTRAINT outbox_events_aggregate_event_key,
    ADD COLUMN aggregate_version BIGINT;

ALTER TABLE outbox_events
    ADD CONSTRAINT outbox_events_aggregate_version_positive
        CHECK (aggregate_version IS NULL OR aggregate_version > 0),
    ADD CONSTRAINT outbox_events_aggregate_event_version_key
        UNIQUE NULLS NOT DISTINCT (
            aggregate_type,
            aggregate_id,
            event_type,
            aggregate_version
        );
