-- REL-122/124: additive endpoint-based candidate projection. Legacy Event-pair search stays readable.

CREATE TABLE candidate_open_hypotheses (
    binding_id UUID PRIMARY KEY,
    candidate_id UUID NOT NULL UNIQUE,
    proposition_id UUID NOT NULL,
    status VARCHAR(16) NOT NULL,
    source_endpoint_id UUID NOT NULL,
    source_endpoint_kind VARCHAR(16) NOT NULL,
    source_event_id UUID,
    target_endpoint_id UUID NOT NULL,
    target_endpoint_kind VARCHAR(16) NOT NULL,
    target_event_id UUID,
    source_endpoint JSONB NOT NULL,
    target_endpoint JSONB NOT NULL,
    admissible_event_ids UUID[] NOT NULL,
    evaluation_fingerprint CHAR(64) NOT NULL,
    binding_version BIGINT NOT NULL,
    discovery_channel VARCHAR(64) NOT NULL,
    discovery_state VARCHAR(24) NOT NULL,
    correlation_id UUID NOT NULL,
    causation_id UUID NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL,
    CONSTRAINT candidate_open_hypothesis_status CHECK (status IN ('ACTIVE', 'RETIRED')),
    CONSTRAINT candidate_open_hypothesis_source_kind CHECK (source_endpoint_kind IN ('MENTION', 'EVENT')),
    CONSTRAINT candidate_open_hypothesis_target_kind CHECK (target_endpoint_kind IN ('MENTION', 'EVENT')),
    CONSTRAINT candidate_open_hypothesis_source_binding CHECK (
        (source_endpoint_kind='MENTION' AND source_event_id IS NULL)
        OR (source_endpoint_kind='EVENT' AND source_event_id IS NOT NULL)),
    CONSTRAINT candidate_open_hypothesis_target_binding CHECK (
        (target_endpoint_kind='MENTION' AND target_event_id IS NULL)
        OR (target_endpoint_kind='EVENT' AND target_event_id IS NOT NULL)),
    CONSTRAINT candidate_open_hypothesis_distinct CHECK (source_endpoint_id <> target_endpoint_id),
    CONSTRAINT candidate_open_hypothesis_version CHECK (binding_version > 0),
    CONSTRAINT candidate_open_hypothesis_hash CHECK (evaluation_fingerprint ~ '^[0-9a-f]{64}$'),
    CONSTRAINT candidate_open_hypothesis_channel CHECK (discovery_channel='EXPLICIT_PROPOSITION'),
    CONSTRAINT candidate_open_hypothesis_state CHECK (discovery_state IN ('QUEUED', 'RETIRED'))
);

CREATE INDEX candidate_open_hypothesis_state_idx
    ON candidate_open_hypotheses(discovery_state, updated_at);

CREATE TABLE candidate_open_hypothesis_inbox (
    message_id UUID PRIMARY KEY,
    binding_id UUID NOT NULL,
    binding_version BIGINT NOT NULL,
    received_at TIMESTAMPTZ NOT NULL,
    CONSTRAINT candidate_open_hypothesis_inbox_version CHECK (binding_version > 0)
);

CREATE TABLE causal_open_candidate_intake (
    candidate_id UUID PRIMARY KEY,
    binding_id UUID NOT NULL,
    proposition_id UUID NOT NULL,
    status VARCHAR(16) NOT NULL,
    source_endpoint JSONB NOT NULL,
    target_endpoint JSONB NOT NULL,
    evaluation_fingerprint CHAR(64) NOT NULL,
    lifecycle_version BIGINT NOT NULL,
    discovery_channel VARCHAR(64) NOT NULL,
    processing_state VARCHAR(32) NOT NULL,
    correlation_id UUID NOT NULL,
    causation_id UUID NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL,
    CONSTRAINT causal_open_candidate_status CHECK (status IN ('ACTIVE', 'RETIRED')),
    CONSTRAINT causal_open_candidate_version CHECK (lifecycle_version > 0),
    CONSTRAINT causal_open_candidate_hash CHECK (evaluation_fingerprint ~ '^[0-9a-f]{64}$'),
    CONSTRAINT causal_open_candidate_state CHECK (
        processing_state IN ('AWAITING_ENDPOINT_SNAPSHOT', 'RETIRED'))
);

CREATE TABLE causal_open_candidate_inbox (
    message_id UUID PRIMARY KEY,
    candidate_id UUID NOT NULL,
    lifecycle_version BIGINT NOT NULL,
    received_at TIMESTAMPTZ NOT NULL,
    CONSTRAINT causal_open_candidate_inbox_version CHECK (lifecycle_version > 0)
);
