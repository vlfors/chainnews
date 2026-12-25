-- Fenced rebuild lease: the run holding it is recorded on the state row; updated_at is its heartbeat.
ALTER TABLE graph_projection_state ADD COLUMN rebuild_run_id UUID REFERENCES graph_rebuild_runs(run_id);

-- Upstream export snapshots a run projected; watermarks are opaque PostgreSQL snapshot horizons.
ALTER TABLE graph_rebuild_runs
    ADD COLUMN events_export_id VARCHAR(64),
    ADD COLUMN events_watermark TEXT,
    ADD COLUMN relations_export_id VARCHAR(64),
    ADD COLUMN relations_watermark TEXT;

CREATE TABLE graph_rebuild_pages (
    run_id UUID NOT NULL REFERENCES graph_rebuild_runs(run_id),
    phase VARCHAR(16) NOT NULL,
    page_number INTEGER NOT NULL,
    item_count INTEGER NOT NULL,
    page_fingerprint VARCHAR(64) NOT NULL,
    projected_at TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (run_id, phase, page_number),
    CONSTRAINT graph_rebuild_page_phase_check CHECK (phase IN ('EVENTS', 'RELATIONS')),
    CONSTRAINT graph_rebuild_page_count_check CHECK (item_count >= 0),
    CONSTRAINT graph_rebuild_page_fingerprint_sha256 CHECK (page_fingerprint ~ '^[0-9a-f]{64}$')
);

-- After the exports are projected a run replays queued online messages up to a captured target
-- (topic partition end offsets) before readiness returns to READY.
ALTER TABLE graph_projection_state DROP CONSTRAINT graph_readiness_check;
ALTER TABLE graph_projection_state ADD CONSTRAINT graph_readiness_check
    CHECK (readiness IN ('READY', 'REBUILDING', 'REPLAYING', 'FAILED'));

ALTER TABLE graph_rebuild_runs DROP CONSTRAINT graph_rebuild_status_check;
ALTER TABLE graph_rebuild_runs ADD CONSTRAINT graph_rebuild_status_check
    CHECK (status IN ('RUNNING', 'REPLAYING', 'COMPLETED', 'FAILED'));
ALTER TABLE graph_rebuild_runs
    ADD COLUMN replay_target JSONB,
    ADD COLUMN replay_started_at TIMESTAMPTZ;
