-- REL-130: graph rebuild audits the authoritative mediated-path snapshot independently
-- from accepted end-to-end relations. Paths never create event_relations.
ALTER TABLE graph_rebuild_runs
    ADD COLUMN paths_export_id VARCHAR(64),
    ADD COLUMN paths_watermark TEXT;

ALTER TABLE graph_rebuild_pages DROP CONSTRAINT graph_rebuild_page_phase_check;
ALTER TABLE graph_rebuild_pages ADD CONSTRAINT graph_rebuild_page_phase_check
    CHECK (phase IN ('EVENTS', 'RELATIONS', 'PATHS'));
