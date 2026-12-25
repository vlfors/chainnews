-- Day 13 reliability contracts: audited outbox requeue and consumer inbox.

ALTER TABLE outbox_events
    ADD COLUMN requeue_count INTEGER NOT NULL DEFAULT 0,
    ADD COLUMN last_requeued_at TIMESTAMPTZ,
    ADD CONSTRAINT outbox_events_requeue_count_non_negative
        CHECK (requeue_count >= 0),
    ADD CONSTRAINT outbox_events_requeue_audit_check
        CHECK (
            (requeue_count = 0 AND last_requeued_at IS NULL)
            OR
            (requeue_count > 0 AND last_requeued_at IS NOT NULL)
        );

CREATE TABLE consumer_inbox (
    consumer_name VARCHAR(150) NOT NULL,
    event_id UUID NOT NULL,
    event_type VARCHAR(100) NOT NULL,
    processed_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,

    CONSTRAINT consumer_inbox_pk
        PRIMARY KEY (consumer_name, event_id),
    CONSTRAINT consumer_inbox_consumer_name_not_blank
        CHECK (btrim(consumer_name) <> ''),
    CONSTRAINT consumer_inbox_event_type_not_blank
        CHECK (btrim(event_type) <> '')
);

CREATE INDEX consumer_inbox_processed_at_idx
    ON consumer_inbox (processed_at);
