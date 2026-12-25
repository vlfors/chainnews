-- Safe diagnosis of one semantic evidence repair. Identifiers, catalog fingerprint and
-- allow-list size only: no article text, prompt or provider body.

ALTER TABLE causal_model_review_calls
    ADD COLUMN semantic_audit JSONB;

ALTER TABLE causal_model_review_calls
    ADD CONSTRAINT causal_model_review_calls_semantic_audit CHECK (
        semantic_audit IS NULL
        OR (
            jsonb_typeof(semantic_audit) = 'object'
            AND semantic_audit ?& ARRAY['invalidEvidenceIds', 'catalogFingerprint', 'allowedEvidenceCount']
            AND (semantic_audit - 'invalidEvidenceIds' - 'catalogFingerprint' - 'allowedEvidenceCount') = '{}'::jsonb
            AND jsonb_typeof(semantic_audit -> 'invalidEvidenceIds') = 'array'
            AND jsonb_typeof(semantic_audit -> 'catalogFingerprint') = 'string'
            AND (semantic_audit ->> 'catalogFingerprint') ~ '^[0-9a-f]{64}$'
            AND jsonb_typeof(semantic_audit -> 'allowedEvidenceCount') = 'number'
            AND (semantic_audit ->> 'allowedEvidenceCount')::numeric >= 0
        )
    );
