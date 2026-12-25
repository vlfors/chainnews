-- Close Stage 3 audit gaps without rewriting already-applied migrations.

-- A cache hit must create a new immutable result for the current target group/binding. Repeated
-- completion inside the same group remains idempotent.
ALTER TABLE causal_analysis_results
    DROP CONSTRAINT causal_analysis_results_semantic_key;

ALTER TABLE causal_analysis_results
    ADD CONSTRAINT causal_analysis_results_semantic_key UNIQUE (
        group_id, candidate_id, candidate_lifecycle_version, evaluation_fingerprint,
        analysis_version, input_fingerprint
    );

-- The current row must equal every projection field of the referenced immutable history version.
CREATE OR REPLACE FUNCTION event_relations_matches_history() RETURNS trigger AS $$
DECLARE
    version_row event_relation_versions%ROWTYPE;
BEGIN
    IF TG_OP = 'UPDATE' AND NEW.relation_version <= OLD.relation_version THEN
        RAISE EXCEPTION 'event relation versions only move forward';
    END IF;
    SELECT * INTO version_row FROM event_relation_versions
    WHERE relation_id = NEW.relation_id AND relation_version = NEW.relation_version;
    IF version_row.relation_id IS NULL
       OR version_row.hypothesis_id IS DISTINCT FROM NEW.hypothesis_id
       OR version_row.source_event_id IS DISTINCT FROM NEW.source_event_id
       OR version_row.target_event_id IS DISTINCT FROM NEW.target_event_id
       OR version_row.relation_type IS DISTINCT FROM NEW.relation_type
       OR version_row.status IS DISTINCT FROM NEW.status
       OR version_row.decision_id IS DISTINCT FROM NEW.decision_id
       OR version_row.decision_version IS DISTINCT FROM NEW.decision_version
       OR version_row.analysis_id IS DISTINCT FROM NEW.analysis_id
       OR version_row.target_generation IS DISTINCT FROM NEW.target_generation
       OR version_row.support_score IS DISTINCT FROM NEW.support_score
       OR version_row.scoring_policy_version IS DISTINCT FROM NEW.scoring_policy_version
       OR version_row.decision_policy_version IS DISTINCT FROM NEW.decision_policy_version
       OR version_row.valid_from IS DISTINCT FROM NEW.valid_from
       OR version_row.valid_until IS DISTINCT FROM NEW.valid_until
       OR version_row.supersedes_version IS DISTINCT FROM NEW.supersedes_version THEN
        RAISE EXCEPTION 'current relation differs from its history version';
    END IF;
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;
