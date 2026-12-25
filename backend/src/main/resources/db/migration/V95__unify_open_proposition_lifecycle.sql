-- REL-140: an extracted proposition keeps one open binding identity while its
-- endpoints move from mentions to canonical Events. Both event-side writers
-- allocate from this sequence so consumers never see competing hypotheses.
CREATE TABLE event_relation_open_proposition_lifecycle (
    proposition_id UUID PRIMARY KEY REFERENCES event_relation_claims(id),
    binding_id UUID NOT NULL UNIQUE,
    lifecycle_version BIGINT NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT event_relation_open_proposition_lifecycle_version CHECK (lifecycle_version > 0)
);
