ALTER TABLE causal_model_review_applications
    ADD COLUMN runtime_manifest JSONB,
    ADD COLUMN runtime_manifest_fingerprint TEXT;

ALTER TABLE causal_model_review_applications
    ADD CONSTRAINT causal_model_review_applications_runtime_manifest_shape CHECK (
        (runtime_manifest IS NULL AND runtime_manifest_fingerprint IS NULL)
        OR (runtime_manifest IS NOT NULL
            AND runtime_manifest_fingerprint ~ '^[0-9a-f]{64}$'
            AND runtime_manifest ->> 'fingerprint' = runtime_manifest_fingerprint)
    );

COMMENT ON COLUMN causal_model_review_applications.runtime_manifest IS
    'Secret-free effective runtime manifest used when applying the review; historical rows before V96 are NULL.';

ALTER TABLE causal_decisions
    ADD COLUMN runtime_manifest JSONB,
    ADD COLUMN runtime_manifest_fingerprint TEXT;

ALTER TABLE causal_decisions
    ADD CONSTRAINT causal_decisions_runtime_manifest_shape CHECK (
        (runtime_manifest IS NULL AND runtime_manifest_fingerprint IS NULL)
        OR (runtime_manifest IS NOT NULL
            AND runtime_manifest_fingerprint ~ '^[0-9a-f]{64}$'
            AND runtime_manifest ->> 'fingerprint' = runtime_manifest_fingerprint)
    );

COMMENT ON COLUMN causal_decisions.runtime_manifest IS
    'Secret-free effective runtime manifest used for the decision; historical rows before V96 are NULL.';
