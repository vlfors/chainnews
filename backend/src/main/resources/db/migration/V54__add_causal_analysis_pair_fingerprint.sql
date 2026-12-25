-- REL-62: the pair's own input (facts, evidence sets, temporal assessment, versions), separate from the group
-- input, and why this analysis ran: NEW_PAIR, RULES_CHANGED, PAIR_CHANGED, GROUP_CHANGED or REUSED.
-- NULL for analyses stored before V54.
ALTER TABLE causal_analysis_results ADD COLUMN pair_fingerprint CHAR(64);
ALTER TABLE causal_analysis_results ADD COLUMN reanalysis_reason VARCHAR(16)
    CONSTRAINT causal_analysis_results_reanalysis_reason CHECK (reanalysis_reason IN
        ('NEW_PAIR', 'RULES_CHANGED', 'PAIR_CHANGED', 'GROUP_CHANGED', 'REUSED'));
CREATE INDEX causal_analysis_results_candidate_completed_idx ON causal_analysis_results (candidate_id, completed_at);
