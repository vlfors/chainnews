-- REL-59: every new analysis of a hypothesis whose latest decision is final (ACCEPT/REJECT) is recorded here,
-- whether the decision was revised (with its reasons) or kept because nothing about the pair changed.
CREATE TABLE causal_decision_revisions (
    analysis_id        UUID        PRIMARY KEY,
    hypothesis_id      UUID        NOT NULL REFERENCES relation_hypotheses (hypothesis_id),
    prior_decision_id  UUID        NOT NULL REFERENCES causal_decisions (decision_id),
    outcome            VARCHAR(16) NOT NULL CONSTRAINT causal_decision_revisions_outcome CHECK (outcome IN ('KEPT', 'REVISED')),
    reasons            JSONB       NOT NULL,
    recorded_at        TIMESTAMPTZ NOT NULL
);
CREATE INDEX causal_decision_revisions_hypothesis_idx ON causal_decision_revisions (hypothesis_id, recorded_at);
CREATE TRIGGER causal_decision_revisions_immutable
    BEFORE UPDATE OR DELETE ON causal_decision_revisions
    FOR EACH ROW EXECUTE FUNCTION validation_row_immutable();
