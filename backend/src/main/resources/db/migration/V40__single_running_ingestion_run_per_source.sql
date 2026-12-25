-- At most one RUNNING ingestion run per source across all application instances (the JVM-local guard did not
-- protect multiple pods). Older duplicate RUNNING rows can only be leftovers of crashed runs: close them first.
UPDATE ingestion_runs stale
SET status = 'FAILED',
    finished_at = CURRENT_TIMESTAMP,
    error_code = 'STALE_RUN_RECOVERED',
    error_message = 'Closed by V40: a newer RUNNING run exists for the same source'
WHERE stale.status = 'RUNNING'
  AND EXISTS (
      SELECT 1 FROM ingestion_runs newer
      WHERE newer.source_id = stale.source_id
        AND newer.status = 'RUNNING'
        AND (newer.started_at, newer.id) > (stale.started_at, stale.id)
  );

CREATE UNIQUE INDEX ingestion_runs_single_running_idx
    ON ingestion_runs (source_id)
    WHERE status = 'RUNNING';
