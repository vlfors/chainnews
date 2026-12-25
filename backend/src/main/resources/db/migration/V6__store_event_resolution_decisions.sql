-- Durable, idempotent evidence for atomic Event resolution outcomes.

CREATE TABLE event_resolution_decisions (
    id UUID PRIMARY KEY,
    mention_id UUID NOT NULL,
    processing_version VARCHAR(150) NOT NULL,
    outcome VARCHAR(32) NOT NULL,
    reason VARCHAR(64) NOT NULL,
    resolution_policy_version VARCHAR(100) NOT NULL,
    selected_candidate_event_id UUID,
    resolved_event_id UUID,
    assignment_id UUID,
    expected_membership_version BIGINT,
    resulting_membership_version BIGINT,
    source_facts JSONB NOT NULL,
    candidate_snapshot JSONB,
    verification_results JSONB NOT NULL,
    active_concurrent_backlog BOOLEAN NOT NULL DEFAULT FALSE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,

    CONSTRAINT event_resolution_decisions_mention_fk
        FOREIGN KEY (mention_id)
        REFERENCES event_mentions (id),
    CONSTRAINT event_resolution_decisions_selected_event_fk
        FOREIGN KEY (selected_candidate_event_id)
        REFERENCES events (id),
    CONSTRAINT event_resolution_decisions_resolved_event_fk
        FOREIGN KEY (resolved_event_id)
        REFERENCES events (id),
    CONSTRAINT event_resolution_decisions_assignment_fk
        FOREIGN KEY (assignment_id)
        REFERENCES event_mention_assignments (id),
    CONSTRAINT event_resolution_decisions_processing_not_blank
        CHECK (btrim(processing_version) <> ''),
    CONSTRAINT event_resolution_decisions_reason_not_blank
        CHECK (btrim(reason) <> ''),
    CONSTRAINT event_resolution_decisions_policy_not_blank
        CHECK (btrim(resolution_policy_version) <> ''),
    CONSTRAINT event_resolution_decisions_outcome_check
        CHECK (outcome IN (
            'ATTACH_EXISTING',
            'CREATE_NEW',
            'DEFER_AMBIGUOUS'
        )),
    CONSTRAINT event_resolution_decisions_versions_non_negative
        CHECK (
            (expected_membership_version IS NULL
                OR expected_membership_version >= 0)
            AND (resulting_membership_version IS NULL
                OR resulting_membership_version >= 0)
        ),
    CONSTRAINT event_resolution_decisions_verification_array
        CHECK (jsonb_typeof(verification_results) = 'array'),
    CONSTRAINT event_resolution_decisions_source_object
        CHECK (jsonb_typeof(source_facts) = 'object'),
    CONSTRAINT event_resolution_decisions_candidate_object
        CHECK (
            candidate_snapshot IS NULL
            OR jsonb_typeof(candidate_snapshot) = 'object'
        ),
    CONSTRAINT event_resolution_decisions_shape_check
        CHECK (
            (
                outcome = 'ATTACH_EXISTING'
                AND selected_candidate_event_id IS NOT NULL
                AND resolved_event_id = selected_candidate_event_id
                AND assignment_id IS NOT NULL
                AND expected_membership_version IS NOT NULL
                AND resulting_membership_version =
                    expected_membership_version + 1
            )
            OR (
                outcome = 'CREATE_NEW'
                AND selected_candidate_event_id IS NULL
                AND resolved_event_id IS NOT NULL
                AND assignment_id IS NOT NULL
                AND expected_membership_version IS NULL
                AND resulting_membership_version = 1
            )
            OR (
                outcome = 'DEFER_AMBIGUOUS'
                AND selected_candidate_event_id IS NULL
                AND resolved_event_id IS NULL
                AND assignment_id IS NULL
                AND expected_membership_version IS NULL
                AND resulting_membership_version IS NULL
            )
        ),
    CONSTRAINT event_resolution_decisions_processing_key
        UNIQUE (mention_id, processing_version)
);

CREATE INDEX event_resolution_decisions_event_created_idx
    ON event_resolution_decisions (resolved_event_id, created_at DESC)
    WHERE resolved_event_id IS NOT NULL;
