-- Evidence Lifecycle Engine v3, milestone M1 (REL-100/109/110).
-- The migration is additive for legacy readers. The only relaxed constraint is
-- event_mentions.event_type: a grounded mention may be retained before its
-- raw type label is mapped to the canonical ontology.

ALTER TABLE event_mentions
    ALTER COLUMN event_type DROP NOT NULL,
    ADD COLUMN raw_type_label VARCHAR(128),
    ADD COLUMN mention_key CHAR(64),
    ADD COLUMN classification_state VARCHAR(24);

UPDATE event_mentions mention
SET raw_type_label = mention.event_type,
    mention_key = md5(mention.extraction_run_id::text || '|' || mention.mention_index::text || '|'
        || mention.statement || '|' || mention.evidence::text)
        || md5(mention.evidence::text || '|' || mention.statement),
    classification_state = 'MAPPED';

-- Keep legacy fixture/import writers compatible while all production writes
-- move to the explicit v3 columns. The trigger derives only missing values;
-- callers that retain an unknown raw label still have to provide it.
CREATE FUNCTION prepare_event_mention_evidence_v3() RETURNS TRIGGER AS $$
BEGIN
    IF NEW.raw_type_label IS NULL THEN
        NEW.raw_type_label := NEW.event_type;
    END IF;
    IF NEW.mention_key IS NULL THEN
        NEW.mention_key := md5(NEW.extraction_run_id::text || '|' || NEW.mention_index::text || '|'
            || NEW.statement || '|' || NEW.evidence::text)
            || md5(NEW.evidence::text || '|' || NEW.statement);
    END IF;
    IF NEW.classification_state IS NULL THEN
        NEW.classification_state := CASE WHEN NEW.event_type IS NULL THEN 'UNMAPPED' ELSE 'MAPPED' END;
    END IF;
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER event_mentions_prepare_evidence_v3
    BEFORE INSERT ON event_mentions
    FOR EACH ROW EXECUTE FUNCTION prepare_event_mention_evidence_v3();

ALTER TABLE event_mentions
    ALTER COLUMN raw_type_label SET NOT NULL,
    ALTER COLUMN mention_key SET NOT NULL,
    ALTER COLUMN classification_state SET NOT NULL,
    ADD CONSTRAINT event_mentions_raw_type_not_blank CHECK (btrim(raw_type_label) <> ''),
    ADD CONSTRAINT event_mentions_key_hash CHECK (mention_key ~ '^[0-9a-f]{64}$'),
    ADD CONSTRAINT event_mentions_classification_state CHECK (
        (classification_state = 'MAPPED' AND event_type IS NOT NULL)
        OR (classification_state IN ('UNMAPPED', 'DISPUTED') AND event_type IS NULL)
    ),
    ADD CONSTRAINT event_mentions_run_stable_key UNIQUE (extraction_run_id, mention_key);

CREATE TABLE event_mention_classification_versions (
    mention_id UUID NOT NULL REFERENCES event_mentions (id),
    version BIGINT NOT NULL,
    raw_type_label VARCHAR(128) NOT NULL,
    mapped_event_type VARCHAR(64),
    state VARCHAR(24) NOT NULL,
    reason_code VARCHAR(64) NOT NULL,
    policy_version VARCHAR(100) NOT NULL,
    material_fingerprint CHAR(64) NOT NULL,
    supersedes_version BIGINT,
    current BOOLEAN NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (mention_id, version),
    CONSTRAINT event_mention_classification_version_positive CHECK (version > 0),
    CONSTRAINT event_mention_classification_raw_not_blank CHECK (btrim(raw_type_label) <> ''),
    CONSTRAINT event_mention_classification_state CHECK (
        (state = 'MAPPED' AND mapped_event_type IS NOT NULL)
        OR (state IN ('UNMAPPED', 'DISPUTED') AND mapped_event_type IS NULL)
    ),
    CONSTRAINT event_mention_classification_reason_not_blank CHECK (btrim(reason_code) <> ''),
    CONSTRAINT event_mention_classification_policy_not_blank CHECK (btrim(policy_version) <> ''),
    CONSTRAINT event_mention_classification_hash CHECK (material_fingerprint ~ '^[0-9a-f]{64}$'),
    CONSTRAINT event_mention_classification_supersession CHECK (
        (version = 1 AND supersedes_version IS NULL)
        OR (version > 1 AND supersedes_version = version - 1)
    )
);

CREATE UNIQUE INDEX event_mention_classification_one_current
    ON event_mention_classification_versions (mention_id) WHERE current;

INSERT INTO event_mention_classification_versions (
    mention_id, version, raw_type_label, mapped_event_type, state, reason_code,
    policy_version, material_fingerprint, supersedes_version, current, created_at
)
SELECT id, 1, raw_type_label, event_type, classification_state, 'LEGACY_BACKFILL',
       'event-classification-backfill-v1',
       md5(raw_type_label || '|' || coalesce(event_type, '-'))
           || md5(coalesce(event_type, '-') || '|' || raw_type_label),
       NULL, TRUE, created_at
FROM event_mentions;

-- Mention assignment is now a versioned decision that also represents
-- UNASSIGNED and terminal technical outcomes. The v2 assignment table stays
-- untouched for rollback and legacy readers.
CREATE TABLE event_mention_assignment_versions (
    mention_id UUID NOT NULL REFERENCES event_mentions (id),
    assignment_version BIGINT NOT NULL,
    state VARCHAR(24) NOT NULL,
    event_id UUID REFERENCES events (id),
    reason_code VARCHAR(64) NOT NULL,
    policy_version VARCHAR(150) NOT NULL,
    material_fingerprint CHAR(64) NOT NULL,
    supersedes_version BIGINT,
    current BOOLEAN NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (mention_id, assignment_version),
    CONSTRAINT event_mention_assignment_v3_version_positive CHECK (assignment_version > 0),
    CONSTRAINT event_mention_assignment_v3_state CHECK (
        (state = 'ASSIGNED' AND event_id IS NOT NULL)
        OR (state IN ('UNASSIGNED', 'TECHNICAL_BLOCKED') AND event_id IS NULL)
    ),
    CONSTRAINT event_mention_assignment_v3_reason_not_blank CHECK (btrim(reason_code) <> ''),
    CONSTRAINT event_mention_assignment_v3_policy_not_blank CHECK (btrim(policy_version) <> ''),
    CONSTRAINT event_mention_assignment_v3_hash CHECK (material_fingerprint ~ '^[0-9a-f]{64}$'),
    CONSTRAINT event_mention_assignment_v3_supersession CHECK (
        (assignment_version = 1 AND supersedes_version IS NULL)
        OR (assignment_version > 1 AND supersedes_version = assignment_version - 1)
    )
);

CREATE UNIQUE INDEX event_mention_assignment_v3_one_current
    ON event_mention_assignment_versions (mention_id) WHERE current;
CREATE INDEX event_mention_assignment_v3_event_current
    ON event_mention_assignment_versions (event_id, mention_id) WHERE current AND event_id IS NOT NULL;

INSERT INTO event_mention_assignment_versions (
    mention_id, assignment_version, state, event_id, reason_code, policy_version,
    material_fingerprint, supersedes_version, current, created_at
)
SELECT assignment.mention_id,
       assignment.assignment_version + 1,
       'ASSIGNED', assignment.event_id, 'LEGACY_BACKFILL', assignment.resolution_policy_version,
       md5(assignment.event_id::text || '|' || (assignment.assignment_version + 1)::text)
           || md5((assignment.assignment_version + 1)::text || '|' || assignment.event_id::text),
       CASE WHEN assignment.assignment_version = 0 THEN NULL ELSE assignment.assignment_version END,
       assignment.active, assignment.created_at
FROM event_mention_assignments assignment;

-- Every proposition side is explicit. A side may point to a grounded mention
-- or retain a stable unresolved endpoint with source evidence and a reason.
CREATE TABLE event_relation_proposition_endpoints (
    proposition_id UUID NOT NULL REFERENCES event_relation_claims (id),
    side VARCHAR(8) NOT NULL,
    endpoint_version BIGINT NOT NULL,
    mention_id UUID REFERENCES event_mentions (id),
    endpoint_key CHAR(64) NOT NULL,
    source_evidence JSONB NOT NULL,
    unresolved_reason VARCHAR(64),
    material_fingerprint CHAR(64) NOT NULL,
    supersedes_version BIGINT,
    current BOOLEAN NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (proposition_id, side, endpoint_version),
    CONSTRAINT event_relation_proposition_endpoint_side CHECK (side IN ('CAUSE', 'EFFECT')),
    CONSTRAINT event_relation_proposition_endpoint_version CHECK (endpoint_version > 0),
    CONSTRAINT event_relation_proposition_endpoint_kind CHECK (
        (mention_id IS NOT NULL AND unresolved_reason IS NULL)
        OR (mention_id IS NULL AND unresolved_reason IS NOT NULL AND btrim(unresolved_reason) <> '')
    ),
    CONSTRAINT event_relation_proposition_endpoint_key_hash CHECK (endpoint_key ~ '^[0-9a-f]{64}$'),
    CONSTRAINT event_relation_proposition_endpoint_evidence CHECK (jsonb_typeof(source_evidence) = 'array'),
    CONSTRAINT event_relation_proposition_endpoint_hash CHECK (material_fingerprint ~ '^[0-9a-f]{64}$')
);

CREATE UNIQUE INDEX event_relation_proposition_endpoint_one_current
    ON event_relation_proposition_endpoints (proposition_id, side) WHERE current;

INSERT INTO event_relation_proposition_endpoints (
    proposition_id, side, endpoint_version, mention_id, endpoint_key, source_evidence,
    unresolved_reason, material_fingerprint, supersedes_version, current, created_at
)
SELECT claim.id, side.name, 1,
       CASE WHEN side.name = 'CAUSE' THEN claim.cause_mention_id ELSE claim.effect_mention_id END,
       md5(claim.id::text || '|' || side.name) || md5(side.name || '|' || claim.id::text),
       claim.evidence, NULL,
       md5(claim.id::text || '|' || side.name || '|MENTION')
           || md5('MENTION|' || side.name || '|' || claim.id::text),
       NULL, TRUE, claim.created_at
FROM event_relation_claims claim
CROSS JOIN (VALUES ('CAUSE'), ('EFFECT')) AS side(name)
WHERE claim.contract_version = 2;

CREATE TABLE event_relation_proposition_binding_versions (
    proposition_id UUID NOT NULL REFERENCES event_relation_claims (id),
    binding_version BIGINT NOT NULL,
    state VARCHAR(24) NOT NULL,
    cause_event_id UUID REFERENCES events (id),
    effect_event_id UUID REFERENCES events (id),
    cause_assignment_version BIGINT,
    effect_assignment_version BIGINT,
    reason_code VARCHAR(64) NOT NULL,
    material_fingerprint CHAR(64) NOT NULL,
    supersedes_version BIGINT,
    current BOOLEAN NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (proposition_id, binding_version),
    CONSTRAINT event_relation_proposition_binding_version CHECK (binding_version > 0),
    CONSTRAINT event_relation_proposition_binding_state CHECK (state IN (
        'PENDING', 'PARTIAL', 'BOUND', 'CONFLICTED', 'SUPERSEDED'
    )),
    CONSTRAINT event_relation_proposition_binding_shape CHECK (
        (state = 'PENDING' AND cause_event_id IS NULL AND effect_event_id IS NULL)
        OR (state = 'PARTIAL' AND ((cause_event_id IS NULL) <> (effect_event_id IS NULL)))
        OR (state = 'BOUND' AND cause_event_id IS NOT NULL AND effect_event_id IS NOT NULL
            AND cause_event_id <> effect_event_id)
        OR (state = 'CONFLICTED' AND cause_event_id IS NOT NULL AND cause_event_id = effect_event_id)
        OR state = 'SUPERSEDED'
    ),
    CONSTRAINT event_relation_proposition_binding_reason_not_blank CHECK (btrim(reason_code) <> ''),
    CONSTRAINT event_relation_proposition_binding_hash CHECK (material_fingerprint ~ '^[0-9a-f]{64}$')
);

CREATE UNIQUE INDEX event_relation_proposition_binding_one_current
    ON event_relation_proposition_binding_versions (proposition_id) WHERE current;
CREATE INDEX event_relation_proposition_binding_events_current
    ON event_relation_proposition_binding_versions (cause_event_id, effect_event_id) WHERE current;

-- Downstream projection used to make duplicate/out-of-order assignment delivery a no-op.
CREATE TABLE candidate_mention_assignments (
    mention_id UUID PRIMARY KEY,
    assignment_version BIGINT NOT NULL,
    state VARCHAR(24) NOT NULL,
    event_id UUID,
    material_fingerprint CHAR(64) NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT candidate_mention_assignments_version CHECK (assignment_version > 0),
    CONSTRAINT candidate_mention_assignments_hash CHECK (material_fingerprint ~ '^[0-9a-f]{64}$')
);

CREATE TABLE candidate_assignment_inbox (
    message_id UUID PRIMARY KEY,
    mention_id UUID NOT NULL,
    assignment_version BIGINT NOT NULL,
    processed_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);
