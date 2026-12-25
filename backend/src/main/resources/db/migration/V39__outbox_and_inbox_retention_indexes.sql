-- Bounded retention batches select only expired terminal rows; without these partial indexes every batch would
-- scan the whole shared outbox. consumer_inbox already has consumer_inbox_processed_at_idx.
CREATE INDEX outbox_events_published_retention_idx
    ON outbox_events (published_at)
    WHERE status = 'PUBLISHED';

CREATE INDEX outbox_events_dead_retention_idx
    ON outbox_events (created_at)
    WHERE status = 'DEAD';
