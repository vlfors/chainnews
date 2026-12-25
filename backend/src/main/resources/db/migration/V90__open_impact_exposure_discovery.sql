-- REL-132/133: mapped but unbound mentions use the same impact/exposure retrieval as canonical Events.
ALTER TABLE candidate_open_hypotheses DROP CONSTRAINT candidate_open_hypothesis_channel;
ALTER TABLE candidate_open_hypotheses ADD CONSTRAINT candidate_open_hypothesis_channel
    CHECK (discovery_channel IN ('EXPLICIT_PROPOSITION', 'SEMANTIC', 'IMPACT_EXPOSURE'));

ALTER TABLE candidate_open_discovery_runs DROP CONSTRAINT candidate_open_discovery_run_channel;
ALTER TABLE candidate_open_discovery_runs ADD CONSTRAINT candidate_open_discovery_run_channel
    CHECK (channel IN ('SEMANTIC', 'IMPACT_EXPOSURE'));
