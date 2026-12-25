-- Causal Analysis v2: immutable pre-assessment hypothesis bindings and assessment contract v2.
-- A pair becomes ready for analysis only when its candidate evaluation is bound to the
-- persistent hypothesis registered by validation.

CREATE TABLE causal_hypothesis_bindings (
    candidate_id UUID NOT NULL,
    lifecycle_version BIGINT NOT NULL,
    evaluation_fingerprint CHAR(64) NOT NULL,
    hypothesis_id UUID NOT NULL,
    run_id UUID NOT NULL,
    target_generation BIGINT NOT NULL,
    source_event_id UUID NOT NULL,
    target_event_id UUID NOT NULL,
    relation_family VARCHAR(32) NOT NULL,
    discovery_fingerprint CHAR(64) NOT NULL,
    registered_at TIMESTAMPTZ NOT NULL,

    CONSTRAINT causal_hypothesis_bindings_pk PRIMARY KEY (candidate_id, lifecycle_version, evaluation_fingerprint),
    CONSTRAINT causal_hypothesis_bindings_direction CHECK (source_event_id <> target_event_id),
    CONSTRAINT causal_hypothesis_bindings_versions CHECK (lifecycle_version > 0 AND target_generation > 0),
    CONSTRAINT causal_hypothesis_bindings_family CHECK (relation_family = 'INFLUENCE'),
    CONSTRAINT causal_hypothesis_bindings_hash CHECK (
        evaluation_fingerprint ~ '^[0-9a-f]{64}$' AND discovery_fingerprint ~ '^[0-9a-f]{64}$'
    )
);

CREATE INDEX causal_hypothesis_bindings_hypothesis_idx ON causal_hypothesis_bindings (hypothesis_id);

CREATE FUNCTION causal_hypothesis_bindings_immutable() RETURNS trigger AS $$
BEGIN
    RAISE EXCEPTION 'causal hypothesis bindings are immutable';
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER causal_hypothesis_bindings_no_change
    BEFORE UPDATE OR DELETE ON causal_hypothesis_bindings
    FOR EACH ROW EXECUTE FUNCTION causal_hypothesis_bindings_immutable();

-- Existing rows are contract v1: no hypothesis, no exact facts or evidence catalog. They are
-- never promoted to v2 and never served from the cache to a v2 consumer.
ALTER TABLE causal_analysis_results
    ADD COLUMN contract_version SMALLINT NOT NULL DEFAULT 1,
    ADD COLUMN hypothesis_id UUID;

ALTER TABLE causal_analysis_results
    ADD CONSTRAINT causal_analysis_results_contract CHECK (
        contract_version IN (1, 2)
        AND (contract_version = 1 OR (
            hypothesis_id IS NOT NULL
            AND (result ->> 'hypothesisId')::uuid = hypothesis_id
            AND (result ->> 'contractVersion')::int = 2
            AND jsonb_typeof(result -> 'evidenceCatalog') = 'array'
            AND (result #>> '{sourceFacts,eventId}')::uuid = source_event_id
            AND (result #>> '{targetFacts,eventId}')::uuid = target_event_id
        ))
    );
