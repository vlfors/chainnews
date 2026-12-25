-- Stage 6 side binding: a claim whose cause is bound to the reporting source's own statement
-- (REPORTER_AS_CAUSE) is not used. An ACTIVE link stands only on its usable claims; when none are
-- left the link is DEFERRED: it is not published, so no candidate and no model call arise from it.
-- deferred_claims lists the excluded claims with their reason, [{"claimId": ..., "reason": ...}].

ALTER TABLE event_relation_claim_links
    ADD COLUMN deferred_claims JSONB NOT NULL DEFAULT '[]';

ALTER TABLE event_relation_claim_links
    DROP CONSTRAINT event_relation_claim_links_status_check;

ALTER TABLE event_relation_claim_links
    ADD CONSTRAINT event_relation_claim_links_status_check
        CHECK (
            (status IN ('ACTIVE', 'DEFERRED') AND cause_event_id <> effect_event_id)
            OR (status = 'SELF_PAIR' AND cause_event_id = effect_event_id)
            OR status = 'REMOVED'
        );

ALTER TABLE event_relation_claim_links
    ADD CONSTRAINT event_relation_claim_links_deferred_check
        CHECK (
            jsonb_typeof(deferred_claims) = 'array'
            AND (status <> 'DEFERRED' OR jsonb_array_length(deferred_claims) > 0)
        );
