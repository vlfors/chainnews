CREATE TABLE event_graph_snapshot_history (
    event_id UUID NOT NULL,
    snapshot_version BIGINT NOT NULL,
    snapshot_fingerprint VARCHAR(64) NOT NULL,
    snapshot JSONB NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (event_id, snapshot_version),
    CONSTRAINT event_graph_snapshot_history_event_fk
        FOREIGN KEY (event_id) REFERENCES events(id),
    CONSTRAINT event_graph_snapshot_history_version_positive
        CHECK (snapshot_version > 0),
    CONSTRAINT event_graph_snapshot_history_fingerprint_sha256
        CHECK (snapshot_fingerprint ~ '^[0-9a-f]{64}$')
);

CREATE INDEX event_graph_snapshot_history_created_idx
    ON event_graph_snapshot_history(created_at);
