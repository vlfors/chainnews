-- Re-extraction never mutates or deletes an earlier run. The superseding run
-- is linked to the run it replaces, so audits and reprocessors can tell them
-- apart. One queued re-extraction per (article, extraction fingerprint) is
-- guaranteed by outbox_events_aggregate_event_key: the event type embeds the
-- fingerprint.

CREATE TABLE event_extraction_run_supersessions (
    superseded_run_id UUID NOT NULL,
    superseding_run_id UUID NOT NULL,
    request_event_id UUID NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,

    CONSTRAINT event_extraction_run_supersessions_pk
        PRIMARY KEY (superseded_run_id, superseding_run_id),
    CONSTRAINT event_extraction_run_supersessions_superseded_fk
        FOREIGN KEY (superseded_run_id)
        REFERENCES event_extraction_runs (id),
    CONSTRAINT event_extraction_run_supersessions_superseding_fk
        FOREIGN KEY (superseding_run_id)
        REFERENCES event_extraction_runs (id),
    CONSTRAINT event_extraction_run_supersessions_distinct_runs
        CHECK (superseded_run_id <> superseding_run_id)
);

CREATE INDEX event_extraction_run_supersessions_superseding_idx
    ON event_extraction_run_supersessions (superseding_run_id);
