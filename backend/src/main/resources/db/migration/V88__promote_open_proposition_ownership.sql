-- Keep an explicit proposition on the open endpoint path after an equivalent
-- MENTION-to-EVENT promotion. The legacy Event-pair generator then treats this
-- projection as the owner instead of scheduling a second logical analysis.

ALTER TABLE event_relation_proposition_pending
    DROP CONSTRAINT event_relation_proposition_pending_status,
    ADD CONSTRAINT event_relation_proposition_pending_status CHECK (
        status IN ('PENDING_CAUSE_BINDING', 'PENDING_EFFECT_BINDING', 'PROMOTED', 'RETIRED')
    );

ALTER TABLE candidate_proposition_pending
    DROP CONSTRAINT candidate_proposition_pending_status,
    ADD CONSTRAINT candidate_proposition_pending_status CHECK (
        status IN ('PENDING_CAUSE_BINDING', 'PENDING_EFFECT_BINDING', 'PROMOTED', 'RETIRED')
    );

CREATE INDEX candidate_proposition_pending_promoted_target_idx
    ON candidate_proposition_pending (resolved_event_id, unresolved_mention_id)
    WHERE status = 'PROMOTED';
