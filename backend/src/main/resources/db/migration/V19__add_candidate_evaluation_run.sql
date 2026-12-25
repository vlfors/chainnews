-- The run that created the active evaluation of a candidate. active_run_id follows every
-- run of the target, while an unchanged evaluation keeps the run that selected it, so an
-- invalidation can name the same run as the earlier selected message.

ALTER TABLE causal_candidates ADD COLUMN evaluation_run_id UUID;

UPDATE causal_candidates SET evaluation_run_id = active_run_id WHERE status = 'ACTIVE';

ALTER TABLE causal_candidates
    ADD CONSTRAINT causal_candidates_evaluation_run_shape CHECK (
        (status = 'ACTIVE' AND evaluation_run_id IS NOT NULL)
        OR (status = 'STALE' AND evaluation_run_id IS NULL)
    ),
    ADD CONSTRAINT causal_candidates_evaluation_run_target_fk
        FOREIGN KEY (evaluation_run_id, target_event_id)
        REFERENCES candidate_search_runs(run_id, target_event_id);

CREATE INDEX causal_candidates_evaluation_run_idx ON causal_candidates (evaluation_run_id)
    WHERE status = 'ACTIVE';
