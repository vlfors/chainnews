-- The outbox is shared by ingestion and event processing. EventMention jobs do
-- not belong to an ingestion run and their aggregate is not an article.

ALTER TABLE outbox_events
    ALTER COLUMN ingestion_run_id DROP NOT NULL,
    DROP CONSTRAINT outbox_events_article_fk,
    DROP CONSTRAINT outbox_events_article_event_key,
    ADD CONSTRAINT outbox_events_aggregate_event_key
        UNIQUE (aggregate_type, aggregate_id, event_type);
